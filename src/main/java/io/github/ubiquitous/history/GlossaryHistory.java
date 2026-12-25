package io.github.ubiquitous.history;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 지금의 용어 사전과 그 변경 이력. versions의 첫 번째가 지금의 내용이고, branch는 이력을 읽은 브랜치다. */
public record GlossaryHistory(List<TermHistory.Version> versions, List<Term> terms, List<TermHistory.Change> changes, boolean complete,
                              String branch) {

    /** 버전마다 파일을 읽으므로 오래 걸리지 않을 만큼만 읽는다. */
    public static final int LIMIT = 300;

    /** 백그라운드에서 부른다. 앞서 읽은 last와 버전이 같으면 다시 비교하지 않고 last를 돌려준다. */
    public static GlossaryHistory read(Project project, @Nullable GlossaryHistory last, ProgressIndicator indicator) throws IOException {
        VirtualFile file = ReadAction.computeBlocking(() -> GlossaryService.getInstance(project).findFile());
        if (file == null) throw new IOException(Texts.get("history.empty"));
        VersionReader reader = project.getService(VersionReader.class);
        if (reader == null) throw new IOException(Texts.get("history.no.vcs"));
        String current = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file).getText());
        List<TermHistory.Version> versions = new ArrayList<>(List.of(new TermHistory.Version(current, null, "", "")));
        // 더 오래된 버전이 있는지 알 수 있게 하나 더 읽는다
        versions.addAll(reader.read(file, LIMIT + 1, indicator));
        String branch = reader.branch(file);
        if (last != null && last.versions.equals(versions) && last.branch.equals(branch)) return last;
        return of(versions, versions.size() <= LIMIT + 1, branch);
    }

    public static GlossaryHistory of(List<TermHistory.Version> versions, boolean complete, String branch) {
        return new GlossaryHistory(List.copyOf(versions), GlossaryMarkdown.parse(versions.getFirst().markdown()), TermHistory.of(versions, complete), complete, branch);
    }

    /** 이력을 읽을 때 알아야 할 점. source는 원본의 이름이며, 파일이 원본이면 null이다. */
    public String note(@Nullable String source) {
        List<String> notes = new ArrayList<>();
        if (committed() && !branch.isEmpty()) notes.add(Texts.get("history.note.branch", branch));
        if (!committed()) notes.add(Texts.get("detail.uncommitted"));
        if (committed() && source != null) notes.add(Texts.get("history.note.source", source));
        if (!complete) notes.add(Texts.get("history.note.limit", LIMIT));
        return String.join("\n", notes);
    }

    /** 파일을 한 번도 커밋하지 않았으면 false다. 이때 모든 용어는 커밋 전에 추가한 것으로 나온다. */
    public boolean committed() {
        return versions.size() > 1;
    }

    /** 지금 있는 용어의 번호. 읽은 뒤에 사전이 바뀌어 찾을 수 없으면 -1이다. */
    public int id(Term term) {
        return terms.indexOf(term);
    }

    /** 용어 하나의 변경을 최신순으로 돌려준다. */
    public List<TermHistory.Change> of(int id) {
        return changes.stream().filter(change -> change.id() == id).toList();
    }
}
