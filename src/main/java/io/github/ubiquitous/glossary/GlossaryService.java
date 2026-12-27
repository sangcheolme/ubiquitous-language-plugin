package io.github.ubiquitous.glossary;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.ubiquitous.settings.GlossarySettings;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceLink;
import io.github.ubiquitous.source.SourceSync;
import io.github.ubiquitous.source.TableChange;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** 프로젝트의 용어 사전 파일을 찾고 읽고 쓴다. 다른 원본을 연결하지 않았으면 마크다운 파일이 유일한 원본이다. */
@Service(Service.Level.PROJECT)
public final class GlossaryService {

    /** 팀의 언어와 상관없이 파일 이름은 하나다. 다른 이름은 설정에서 경로로 지정한다. */
    private static final String FILE = "glossary.md";

    private static final Glossary EMPTY = new Glossary(List.of());

    private record Cached(VirtualFile file, long stamp, Glossary glossary, List<String> columns, Map<String, String> titles,
                          @Nullable SourceLink link, boolean edited, int unread) {
    }

    private final Project project;
    private volatile Cached cached;

    public GlossaryService(Project project) {
        this.project = project;
    }

    public static GlossaryService getInstance(Project project) {
        return project.getService(GlossaryService.class);
    }

    /** 설정한 경로가 있으면 그 파일만, 없으면 프로젝트 루트와 docs 폴더에서 {@link #FILE}을 찾는다. */
    public @Nullable VirtualFile findFile() {
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        if (FileUtil.isAbsolute(path())) return LocalFileSystem.getInstance().findFileByPath(path());
        if (root == null) return null;
        VirtualFile found = root.findFileByRelativePath(path());
        return found != null || configured() ? found : root.findFileByRelativePath("docs/" + FILE);
    }

    private boolean configured() {
        return !GlossarySettings.getInstance(project).path().isEmpty();
    }

    /** 사전 파일이 없을 때 새로 만들 경로. */
    public String path() {
        return configured() ? FileUtil.toCanonicalPath(FileUtil.toSystemIndependentName(GlossarySettings.getInstance(project).path())) : FILE;
    }

    public List<Term> terms() {
        return glossary().terms();
    }

    /** 사전이 바뀌지 않았으면 앞서 읽은 것을 그대로 돌려준다. */
    public Glossary glossary() {
        return ReadAction.computeBlocking(() -> {
            VirtualFile file = findFile();
            Document document = file == null ? null : FileDocumentManager.getInstance().getDocument(file);
            if (document == null) return EMPTY;
            Cached last = cached;
            if (last != null && last.file.equals(file) && last.stamp == document.getModificationStamp()) {
                return last.glossary;
            }
            Glossary glossary = new Glossary(GlossaryMarkdown.parse(document.getText()), NamingRules.read(document.getText()));
            SourceLink link = SourceLink.of(document.getText());
            cached = new Cached(file, document.getModificationStamp(), glossary,
                    GlossaryMarkdown.columns(document.getText()), GlossaryMarkdown.titles(document.getText()),
                    link, link != null && link.edited(document.getText()), GlossaryMarkdown.unread(document.getText()));
            return glossary;
        });
    }

    /** 표에 보여 줄 열. 사용자가 더한 열도 들어 있다. */
    public List<String> columns() {
        glossary();
        Cached last = cached;
        return findFile() == null || last == null ? GlossaryMarkdown.columns("") : last.columns;
    }

    /** 화면에 보여 줄 열 제목. 사용자가 더한 열은 이름이 곧 제목이다. */
    public String title(String column) {
        glossary();
        Cached last = cached;
        Map<String, String> titles = findFile() == null || last == null ? GlossaryMarkdown.titles("") : last.titles;
        return titles.getOrDefault(column, column);
    }

    /** 파일 대신 원본으로 쓰는 곳. 파일이 원본이면 null이다. */
    public @Nullable SourceLink link() {
        glossary();
        Cached last = cached;
        return findFile() == null || last == null ? null : last.link;
    }

    /** 원본에서 가져온 뒤 누가 파일의 표를 직접 고쳤다. */
    public boolean copyEdited() {
        return link() != null && cached.edited;
    }

    /** 용어 표에 있지만 용어로 읽지 못한 행의 수. */
    public int unread() {
        glossary();
        Cached last = cached;
        return findFile() == null || last == null ? 0 : last.unread;
    }

    /** 팀의 이름 규칙. 길이를 줄이지 않고 파일에 적힌 그대로 돌려준다. */
    public String rules() {
        return NamingRules.read(text());
    }

    /** 이름 규칙은 다른 원본을 연결해도 파일에만 저장한다. before는 고치기 전에 보여 준 규칙이다. */
    public void updateRules(String before, String rules) throws IOException {
        writeFile(Texts.get("rules.title"), markdown -> {
            if (!NamingRules.read(markdown).equals(before)) throw new IllegalArgumentException(Texts.get("rules.changed"));
            return NamingRules.write(markdown, rules);
        });
    }

    /** 표를 원본의 내용으로 바꾼다. rows의 첫 행은 머리글이다. */
    public void pull(GlossarySource source, String location, List<List<String>> rows) throws IOException {
        writeFile(Texts.get("command.pull"), markdown -> {
            String result = SourceLink.pull(markdown, source, location, rows);
            // 원본을 잘못 고쳐 용어를 하나도 읽지 못하면 지금의 사본을 지킨다
            if (GlossaryMarkdown.parse(result).isEmpty()) throw new IllegalArgumentException(Texts.get("source.no.terms"));
            return result;
        });
    }

    /** 파일을 다시 원본으로 쓴다. */
    public void disconnect() throws IOException {
        writeFile(Texts.get("source.change"), SourceLink::remove);
    }

    /** 사전에서 이미 쓰는 분류. */
    public List<String> types() {
        return terms().stream().map(term -> term.get(GlossaryMarkdown.TYPE)).filter(type -> !type.isEmpty()).distinct().toList();
    }

    public List<String> newTermColumns() {
        return ReadAction.computeBlocking(() -> {
            VirtualFile file = findFile();
            Document document = file == null ? null : FileDocumentManager.getInstance().getDocument(file);
            return GlossaryMarkdown.newTermColumns(document == null ? "" : document.getText());
        });
    }

    /** EDT에서 호출한다. 자동 탐색으로 찾은 파일이 없으면 프로젝트 루트에 새로 만든다. */
    public void add(List<Term> terms) throws IOException {
        if (terms.isEmpty()) return;
        write(Texts.get("command.add"), markdown -> GlossaryMarkdown.merge(markdown, List.of(), terms));
    }

    /** 용어의 한 칸을 고친다. 표에 없는 열이면 더한다. */
    public void update(Term term, String column, String value) throws IOException {
        update(term, Map.of(column, value));
    }

    /** 용어의 여러 칸을 한 번에 고친다. changes의 값은 열 이름과 새 값이다. */
    public void update(Term term, Map<String, String> changes) throws IOException {
        write(Texts.get("command.edit"), markdown -> {
            int line = lineOf(markdown, term);
            return GlossaryMarkdown.merge(markdown, changes.entrySet().stream()
                    .map(change -> new GlossaryMarkdown.Edit(line, change.getKey(), change.getValue())).toList(), List.of());
        });
    }

    public void delete(List<Term> terms) throws IOException {
        if (terms.isEmpty()) return;
        write(Texts.get("command.delete"), markdown -> GlossaryMarkdown.delete(markdown,
                terms.stream().map(term -> lineOf(markdown, term)).toList()));
    }

    /** 가져오기 한 번을 실행 취소 한 번으로 되돌릴 수 있게 묶는다. changes의 값은 열 이름과 새 값이다. */
    public void merge(Map<Term, Map<String, String>> changes, List<Term> newTerms) throws IOException {
        write(Texts.get("command.import"), markdown -> {
            // 미리보기를 보는 동안 파일이 바뀌었으면 엉뚱한 행을 고칠 수 있다
            Set<Term> current = new HashSet<>(GlossaryMarkdown.parse(markdown));
            if (!current.containsAll(changes.keySet())) {
                throw new IllegalArgumentException(Texts.get("error.changed.import"));
            }
            List<GlossaryMarkdown.Edit> edits = new ArrayList<>();
            changes.forEach((term, values) -> values.forEach((column, value) ->
                    edits.add(new GlossaryMarkdown.Edit(term.line(), column, value))));
            return GlossaryMarkdown.merge(markdown, edits, newTerms);
        });
    }

    public void addColumn(String title) throws IOException {
        write(Texts.get("command.column"), markdown -> GlossaryMarkdown.addColumn(markdown, title));
    }

    /** 창에 보이는 줄 번호는 오래되었을 수 있으므로, 지금 파일에서 같은 용어인지 확인한다. */
    private static int lineOf(String markdown, Term term) {
        List<Term> terms = GlossaryMarkdown.parse(markdown);
        if (terms.contains(term)) return term.line();
        List<Term> same = terms.stream().filter(other -> new Term(other.word(), other.code(), other.description(),
                term.line(), other.extras()).equals(term)).toList();
        if (same.size() != 1) throw new IllegalArgumentException(Texts.get("error.changed"));
        return same.getFirst().line();
    }

    /** git pull처럼 IDE 밖에서 바뀐 내용을 읽는다. async면 다 읽은 뒤 VFS 이벤트로 알린다. */
    public void refresh(boolean async) {
        // 프로젝트 밖의 파일은 IDE가 지켜보지 않아 새로 생겨도 모른다. 읽기 잠금 안에서는 찾을 수 없으므로 여기서 찾아 둔다
        if (FileUtil.isAbsolute(path())) LocalFileSystem.getInstance().refreshAndFindFileByPath(path());
        VirtualFile root = ProjectUtil.guessProjectDir(project), file = findFile();
        if (root != null) root.refresh(async, false);
        if (file != null) file.refresh(async, false);
    }

    /** 원본에 저장한다. 원본이 다른 곳에 있으면 그곳에 먼저 저장하고 파일의 사본을 맞춘다. */
    private void write(String name, UnaryOperator<String> edit) throws IOException {
        refresh(false);
        SourceLink link = link();
        if (link == null) {
            writeFile(name, edit);
            return;
        }
        GlossarySource source = link.source();
        if (copyEdited()) throw new IOException(Texts.get("source.edited", source.name()));
        // 그사이 다른 사람이 고친 내용 위에 저장하도록 지금의 원본을 먼저 읽는다
        GlossarySource.Table before = progress(Texts.get("source.reading", source.name()), true, () -> source.read(link.location()));
        String latest = SourceLink.pull(text(), source, link.location(), before.rows());
        TableChange change;
        List<List<String>> expected;
        try {
            expected = GlossaryMarkdown.rows(edit.apply(latest));
            change = TableChange.between(GlossaryMarkdown.rows(latest), expected);
        } catch (IllegalArgumentException e) {
            // 고치려던 용어가 원본에서 바뀌었다. 바뀐 내용을 보고 다시 고칠 수 있게 사본을 맞춰 둔다
            copy(link, latest);
            throw new IOException(e.getMessage(), e);
        }
        if (change.isEmpty()) {
            copy(link, latest);
            return;
        }
        Saved result = save(source, link.location(), before, change, expected);
        copy(link, SourceLink.pull(text(), source, link.location(), result.rows));
        // 답을 받지 못했을 뿐 저장됐을 수도 있으므로, 실패해도 사본은 지금의 원본과 맞춘다
        if (result.failure != null) throw result.failure;
        warnConcurrent(source, result.rows, expected);
    }

    /** 파일에만 있는 용어를 아직 연결하지 않은 원본에 더한다. 저장한 뒤의 표를 돌려주며 파일은 고치지 않는다. EDT에서 부른다. */
    public List<List<String>> upload(GlossarySource source, String location, GlossarySource.Table before, List<Term> terms) throws IOException {
        String latest = GlossaryMarkdown.replaceTables("", "", before.rows());
        List<List<String>> expected = GlossaryMarkdown.rows(GlossaryMarkdown.merge(latest, List.of(), terms));
        Saved result = save(source, location, before, TableChange.between(GlossaryMarkdown.rows(latest), expected), expected);
        if (result.failure != null) throw result.failure;
        warnConcurrent(source, result.rows, expected);
        return result.rows;
    }

    /** 원본에 저장한 뒤의 표. 저장하지 못했으면 failure가 있다. */
    private record Saved(List<List<String>> rows, @Nullable IOException failure) {
    }

    private Saved save(GlossarySource source, String location, GlossarySource.Table before, TableChange change,
                       List<List<String>> expected) throws IOException {
        return progress(Texts.get("source.saving", source.name()), false, () -> {
            IOException failure = null;
            try {
                source.write(location, before, change);
            } catch (IOException e) {
                failure = e;
            }
            try {
                return new Saved(source.read(location).rows(), failure);
            } catch (IOException e) {
                // 저장은 끝났으므로 오류로 알리면 두 번 저장하게 된다
                return new Saved(failure == null ? expected : before.rows(), failure);
            }
        });
    }

    /** 읽고 저장하는 사이에 행이 밀렸으면 다른 용어를 고쳤을 수 있다. */
    private void warnConcurrent(GlossarySource source, List<List<String>> after, List<List<String>> expected) {
        List<List<String>> saved = GlossaryMarkdown.rows(GlossaryMarkdown.replaceTables("", "", after));
        if (!contains(saved, expected)) SourceSync.warn(project, Texts.get("source.concurrent", source.name()));
    }

    /**
     * 저장하려던 내용이 saved에 모두 있다. 순서를 스스로 정하는 원본도 있으므로 행과 열의 순서는 보지 않고,
     * 자동 번호처럼 원본이 새 행에 채운 값은 무시한다.
     */
    private static boolean contains(List<List<String>> saved, List<List<String>> expected) {
        List<Map<String, String>> left = new ArrayList<>(cells(saved)), missing = new ArrayList<>();
        if (saved.size() != expected.size()) return false;
        // 대부분의 행은 그대로이므로 똑같은 행부터 뺀다
        Map<Map<String, String>, Integer> counts = new HashMap<>();
        for (Map<String, String> row : left) counts.merge(row, 1, Integer::sum);
        for (Map<String, String> row : cells(expected)) {
            if (counts.getOrDefault(row, 0) > 0) counts.merge(row, -1, Integer::sum);
            else missing.add(row);
        }
        left.removeIf(row -> counts.merge(row, -1, Integer::sum) < 0);
        for (Map<String, String> row : missing) {
            Map<String, String> found = left.stream().filter(other -> other.entrySet().containsAll(row.entrySet())).findFirst().orElse(null);
            if (found == null) return false;
            left.remove(found);
        }
        return true;
    }

    /** 행마다 열의 이름과 값. 빈 칸은 뺀다. */
    private static List<Map<String, String>> cells(List<List<String>> rows) {
        List<String> header = rows.getFirst();
        return rows.stream().skip(1).map(row -> IntStream.range(0, header.size()).filter(i -> !row.get(i).isEmpty()).boxed()
                .collect(Collectors.toMap(header::get, row::get, (first, second) -> first + "\n" + second))).toList();
    }

    private <T> T progress(String title, boolean cancelable, ThrowableComputable<T, IOException> work) throws IOException {
        return ProgressManager.getInstance().runProcessWithProgressSynchronously(work, title, cancelable, project);
    }

    private String text() {
        return ReadAction.computeBlocking(() -> {
            VirtualFile file = findFile();
            Document document = file == null ? null : FileDocumentManager.getInstance().getDocument(file);
            return document == null ? "" : document.getText();
        });
    }

    /** 원본에 저장한 내용은 파일만 되돌릴 수 없으므로 실행 취소에 남기지 않는다. */
    private void copy(SourceLink link, String markdown) throws IOException {
        VirtualFile file = findFile();
        Document document = file == null ? null : FileDocumentManager.getInstance().getDocument(file);
        if (document == null || !link.sameAs(link())) throw new IOException(Texts.get("error.changed"));
        if (markdown.equals(document.getText())) return;
        CommandProcessor.getInstance().runUndoTransparentAction(() -> WriteAction.run(() -> {
            document.setText(markdown);
            FileDocumentManager.getInstance().saveDocument(document);
        }));
    }

    private void writeFile(String name, UnaryOperator<String> edit) throws IOException {
        VirtualFile current = findFile(), root = ProjectUtil.guessProjectDir(project);
        if (current == null && root != null && root.isInLocalFileSystem()) {
            // 밖에서 막 만든 파일을 IDE가 아직 모르면 같은 자리에 또 만들려다 실패한다
            for (String path : List.of(path(), "docs/" + FILE)) {
                if (!FileUtil.isAbsolute(path)) LocalFileSystem.getInstance().refreshAndFindFileByPath(root.getPath() + "/" + path);
            }
            current = findFile();
        }
        // git pull처럼 IDE 밖에서 바뀐 내용을 먼저 읽어야 저장할 때 충돌하지 않는다
        if (current != null) current.refresh(false, false);
        try {
            WriteCommandAction.writeCommandAction(project).withName(name).run(() -> {
                VirtualFile file = findFile();
                if (file == null) file = create();
                Document document = FileDocumentManager.getInstance().getDocument(file);
                if (document == null) throw new IOException(Texts.get("error.glossary.open", file.getPath()));
                String result = edit.apply(document.getText());
                if (result.equals(document.getText())) return;
                document.setText(result);
                FileDocumentManager.getInstance().saveDocument(document);
            });
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    /** 설정한 경로에 만들고, 폴더가 없으면 함께 만든다. 설정하지 않았으면 프로젝트 루트에 만든다. */
    private VirtualFile create() throws IOException {
        String path = path();
        if (!path.toLowerCase(Locale.ROOT).endsWith(".md")) throw new IOException(Texts.get("error.not.markdown", path));
        String directory = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
        VirtualFile parent;
        if (FileUtil.isAbsolute(path)) {
            parent = VfsUtil.createDirectoryIfMissing(directory);
        } else {
            VirtualFile root = ProjectUtil.guessProjectDir(project);
            if (root == null) throw new IOException(Texts.get("error.no.root"));
            parent = directory.isEmpty() ? root : VfsUtil.createDirectoryIfMissing(root, directory);
        }
        if (parent == null) throw new IOException(Texts.get("error.open", path));
        VirtualFile file = parent.createChildData(this, path.substring(path.lastIndexOf('/') + 1));
        file.setBinaryContent(("# " + Texts.get("glossary.heading") + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return file;
    }
}
