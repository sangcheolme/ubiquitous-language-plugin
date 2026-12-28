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
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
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

/**
 * Finds, reads and writes the project's glossary file. Unless another source is linked, the Markdown file is the only
 * source.
 */
@Service(Service.Level.PROJECT)
public final class GlossaryService {

    /** There is one file name, whatever language the team uses. Other names are set as a path in the settings. */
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

    /**
     * Uses only the path in the settings if there is one; otherwise looks for {@link #FILE} in the project root and the
     * docs folder.
     */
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

    /** Where to create the glossary file when there is none. */
    public String path() {
        return configured() ? FileUtil.toCanonicalPath(FileUtil.toSystemIndependentName(GlossarySettings.getInstance(project).path()))
                : FILE;
    }

    public List<Term> terms() {
        return glossary().terms();
    }

    /** Returns the glossary read before if it has not changed. */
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

    /** The columns to show in the table, including those added by the user. */
    public List<String> columns() {
        glossary();
        Cached last = cached;
        return findFile() == null || last == null ? GlossaryMarkdown.columns("") : last.columns;
    }

    /** The column title to show. For a column added by the user, the name is the title. */
    public String title(String column) {
        glossary();
        Cached last = cached;
        Map<String, String> titles = findFile() == null || last == null ? GlossaryMarkdown.titles("") : last.titles;
        return titles.getOrDefault(column, column);
    }

    /** The source used instead of the file, or null when the file is the source. */
    public @Nullable SourceLink link() {
        glossary();
        Cached last = cached;
        return findFile() == null || last == null ? null : last.link;
    }

    /** Someone edited the table in the file after it was fetched from the source. */
    public boolean copyEdited() {
        return link() != null && cached.edited;
    }

    /**
     * Replacing the marker or the table inside a merge conflict would leave the conflict marks behind and lose one side.
     */
    public void checkConflicts() throws IOException {
        if (SourceLink.conflicted(text())) throw new IOException(Texts.get("source.conflict"));
    }

    /** The number of glossary rows that could not be read as terms. */
    public int unread() {
        glossary();
        Cached last = cached;
        return findFile() == null || last == null ? 0 : last.unread;
    }

    /** The team's naming rules as written in the file, without shortening. */
    public String rules() {
        return NamingRules.read(text());
    }

    /**
     * Naming rules are stored in the file even when another source is linked. {@code before} is the text shown before
     * the edit.
     */
    public void updateRules(String before, String rules) throws IOException {
        writeFile(Texts.get("rules.title"), markdown -> {
            if (!NamingRules.read(markdown).equals(before)) throw new IllegalArgumentException(Texts.get("rules.changed"));
            return NamingRules.write(markdown, rules);
        });
    }

    /**
     * Replaces the table with the content of the source. The first of {@code rows} is the header. {@code asked} means
     * the user requested it; otherwise no window about a read-only file is shown.
     */
    public void pull(GlossarySource source, String location, List<List<String>> rows, boolean asked) throws IOException {
        checkConflicts();
        writeFile(Texts.get("command.pull"), asked, markdown -> {
            String result = SourceLink.pull(markdown, source, location, rows);
            // If a bad edit in the source leaves no readable terms, keep the current copy
            if (GlossaryMarkdown.parse(result).isEmpty()) throw new IllegalArgumentException(Texts.get("source.no.terms"));
            return result;
        });
    }

    /** Makes the file the source again. */
    public void disconnect() throws IOException {
        refresh(false);
        checkConflicts();
        writeFile(Texts.get("source.change"), SourceLink::remove);
    }

    /** The types already used in the glossary. */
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

    /** Call this on the EDT. Creates a file in the project root if none is found automatically. */
    public void add(List<Term> terms) throws IOException {
        if (terms.isEmpty()) return;
        List<Term> seen = terms();
        write(Texts.get("command.add"), markdown -> {
            checkNew(markdown, seen, terms);
            return GlossaryMarkdown.merge(markdown, List.of(), terms);
        });
    }

    /**
     * Throws when a term is already in the glossary. If someone else just added a term with the same word or code name,
     * the user has not seen it yet, so that counts too. A word with two code names the user knows about is allowed.
     */
    private static void checkNew(String markdown, List<Term> seen, List<Term> newTerms) {
        Set<String> known = seen.stream().map(GlossaryService::key).collect(Collectors.toSet());
        for (Term term : GlossaryMarkdown.parse(markdown)) {
            for (Term added : newTerms) {
                boolean word = term.word().equalsIgnoreCase(added.word()), code = term.code().equalsIgnoreCase(added.code());
                if (word && code || (word || code) && !known.contains(key(term))) {
                    throw new IllegalArgumentException(Texts.get("error.term.exists", term.word(), term.code()));
                }
            }
        }
    }

    private static String key(Term term) {
        return (term.word() + "\n" + term.code()).toLowerCase(Locale.ROOT);
    }

    /** Edits one value of a term. Adds the column if the table does not have it. */
    public void update(Term term, String column, String value) throws IOException {
        update(term, Map.of(column, value));
    }

    /** Edits several values of a term at once. {@code changes} maps column names to new values. */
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

    /**
     * Groups an import so that a single undo reverts it. The values of {@code changes} map column names to new values.
     */
    public void merge(Map<Term, Map<String, String>> changes, List<Term> newTerms) throws IOException {
        List<Term> seen = terms();
        write(Texts.get("command.import"), markdown -> {
            // If the file changed during the preview, the wrong row could be edited
            Set<Term> current = new HashSet<>(GlossaryMarkdown.parse(markdown));
            if (!current.containsAll(changes.keySet())) {
                throw new IllegalArgumentException(Texts.get("error.changed.import"));
            }
            checkNew(markdown, seen, newTerms);
            List<GlossaryMarkdown.Edit> edits = new ArrayList<>();
            changes.forEach((term, values) -> values.forEach((column, value) ->
                    edits.add(new GlossaryMarkdown.Edit(term.line(), column, value))));
            return GlossaryMarkdown.merge(markdown, edits, newTerms);
        });
    }

    public void addColumn(String title) throws IOException {
        write(Texts.get("command.column"), markdown -> GlossaryMarkdown.addColumn(markdown, title));
    }

    /** The line number in the window may be outdated, so check that the current file has the same term there. */
    private static int lineOf(String markdown, Term term) {
        List<Term> terms = GlossaryMarkdown.parse(markdown);
        if (terms.contains(term)) return term.line();
        List<Term> same = terms.stream().filter(other -> new Term(other.word(), other.code(), other.description(),
                term.line(), other.extras()).equals(term)).toList();
        if (same.size() != 1) throw new IllegalArgumentException(Texts.get("error.changed"));
        return same.getFirst().line();
    }

    /**
     * Reads changes made outside the IDE, for example by git pull. With {@code async}, a VFS event reports when it is
     * done.
     */
    public void refresh(boolean async) {
        // The IDE does not watch files outside the project and does not notice new ones. They cannot be looked up
        // inside a read action, so do it here
        if (FileUtil.isAbsolute(path())) LocalFileSystem.getInstance().refreshAndFindFileByPath(path());
        VirtualFile root = ProjectUtil.guessProjectDir(project), file = findFile();
        if (root != null) root.refresh(async, false);
        if (file != null) file.refresh(async, false);
    }

    /** Saves to the source. If it is elsewhere, saves there first and then updates the copy in the file. */
    private void write(String name, UnaryOperator<String> edit) throws IOException {
        refresh(false);
        SourceLink link = link();
        if (link == null) {
            writeFile(name, edit);
            return;
        }
        // If the copy cannot be updated, do not save to the source either
        checkConflicts();
        checkWritable(findFile(), true);
        GlossarySource source = link.source();
        if (copyEdited()) throw new IOException(Texts.get("source.edited", source.name()));
        // Read the source first so that the edit goes on top of what others changed in the meantime
        GlossarySource.Table before = progress(Texts.get("source.reading", source.name()), true, () -> source.read(link.location()));
        String latest = SourceLink.pull(text(), source, link.location(), before.rows());
        TableChange change;
        List<List<String>> expected;
        try {
            expected = GlossaryMarkdown.rows(edit.apply(latest));
            change = TableChange.between(GlossaryMarkdown.rows(latest), expected);
        } catch (IllegalArgumentException e) {
            // The term changed in the source. Update the copy so that the user can see the change and edit again
            copy(link, latest);
            throw new IOException(e.getMessage(), e);
        }
        if (change.isEmpty()) {
            copy(link, latest);
            return;
        }
        Saved result = save(source, link.location(), before, change, expected);
        copy(link, SourceLink.pull(text(), source, link.location(), result.rows));
        // The answer may be lost although the save succeeded, so update the copy from the source even on failure
        if (result.failure != null) throw result.failure;
        warnConcurrent(source, result.rows, expected);
    }

    /**
     * Adds terms that exist only in the file to a source that is not linked yet. Returns the table after saving and
     * leaves the file alone. Call this on the EDT.
     */
    public List<List<String>> upload(GlossarySource source, String location, GlossarySource.Table before,
            List<Term> terms) throws IOException {
        checkConflicts();
        checkWritable(findFile(), true);
        String latest = GlossaryMarkdown.replaceTables("", "", before.rows());
        List<List<String>> expected = GlossaryMarkdown.rows(GlossaryMarkdown.merge(latest, List.of(), terms));
        Saved result = save(source, location, before, TableChange.between(GlossaryMarkdown.rows(latest), expected), expected);
        if (result.failure != null) throw result.failure;
        warnConcurrent(source, result.rows, expected);
        return result.rows;
    }

    /** The table after saving to the source. {@code failure} is set when it was not saved. */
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
                // The save is done; reporting an error would make the user save twice
                return new Saved(failure == null ? expected : before.rows(), failure);
            }
        });
    }

    /** If rows moved between reading and saving, another term may have been edited. */
    private void warnConcurrent(GlossarySource source, List<List<String>> after, List<List<String>> expected) {
        List<List<String>> saved = GlossaryMarkdown.rows(GlossaryMarkdown.replaceTables("", "", after));
        if (!contains(saved, expected)) SourceSync.warn(project, Texts.get("source.concurrent", source.name()));
    }

    /**
     * Whether {@code saved} holds everything that was to be saved. Some sources choose their own order, so the order of
     * rows and columns is ignored, and so are values the source fills in for new rows, such as automatic numbers.
     */
    private static boolean contains(List<List<String>> saved, List<List<String>> expected) {
        List<Map<String, String>> left = new ArrayList<>(cells(saved)), missing = new ArrayList<>();
        if (saved.size() != expected.size()) return false;
        // Most rows are unchanged, so remove identical ones first
        Map<Map<String, String>, Integer> counts = new HashMap<>();
        for (Map<String, String> row : left) counts.merge(row, 1, Integer::sum);
        for (Map<String, String> row : cells(expected)) {
            if (counts.getOrDefault(row, 0) > 0) counts.merge(row, -1, Integer::sum);
            else missing.add(row);
        }
        left.removeIf(row -> counts.merge(row, -1, Integer::sum) < 0);
        for (Map<String, String> row : missing) {
            Map<String, String> found = left.stream().filter(other -> other.entrySet().containsAll(row.entrySet())).findFirst()
                    .orElse(null);
            if (found == null) return false;
            left.remove(found);
        }
        return true;
    }

    /** The column names and values of each row, without empty cells. */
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

    /** What was saved to the source cannot be reverted in the file alone, so this is kept out of undo. */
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

    /**
     * Editing a read-only document throws an unchecked exception. When {@code ask} is true, the IDE can offer to make
     * the file writable, such as one locked by version control. Call this on the EDT, outside a write action.
     */
    private void checkWritable(@Nullable VirtualFile file, boolean ask) throws IOException {
        if (file == null) return;
        boolean writable = ask ? !ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(List.of(file)).hasReadonlyFiles()
                : file.isWritable();
        if (!writable) throw new IOException(Texts.get("error.read.only", file.getPresentableUrl()));
    }

    private void writeFile(String name, UnaryOperator<String> edit) throws IOException {
        writeFile(name, true, edit);
    }

    private void writeFile(String name, boolean ask, UnaryOperator<String> edit) throws IOException {
        VirtualFile current = findFile(), root = ProjectUtil.guessProjectDir(project);
        if (current == null && root != null && root.isInLocalFileSystem()) {
            // If the IDE does not know a file just created outside, creating it again would fail
            for (String path : List.of(path(), "docs/" + FILE)) {
                if (!FileUtil.isAbsolute(path)) LocalFileSystem.getInstance().refreshAndFindFileByPath(root.getPath() + "/" + path);
            }
            current = findFile();
        }
        // Read changes made outside the IDE first, for example by git pull, to avoid a conflict when saving
        if (current != null) current.refresh(false, false);
        try {
            String before = text();
            if (current != null && !edit.apply(before).equals(before)) checkWritable(current, ask);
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

    /** Creates the file at the path in the settings, with its folders, or in the project root when no path is set. */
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
