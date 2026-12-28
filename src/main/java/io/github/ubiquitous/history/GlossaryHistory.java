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

/**
 * The current glossary and its history. The first of {@code versions} is the current content, and {@code branch} is the
 * branch the history was read from.
 */
public record GlossaryHistory(List<TermHistory.Version> versions, List<Term> terms, List<TermHistory.Change> changes, boolean complete,
                              String branch) {

    /** Every version means reading a file, so the number is limited to keep this fast. */
    public static final int LIMIT = 300;

    /**
     * Call this in the background. If the versions are the same as in {@code last}, returns {@code last} without
     * comparing again.
     */
    public static GlossaryHistory read(Project project, @Nullable GlossaryHistory last, ProgressIndicator indicator) throws IOException {
        VirtualFile file = ReadAction.computeBlocking(() -> GlossaryService.getInstance(project).findFile());
        if (file == null) throw new IOException(Texts.get("history.empty"));
        VersionReader reader = project.getService(VersionReader.class);
        if (reader == null) throw new IOException(Texts.get("history.no.vcs"));
        String current = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file).getText());
        List<TermHistory.Version> versions = new ArrayList<>(List.of(new TermHistory.Version(current, null, "", "")));
        // Read one more to know whether older versions exist
        versions.addAll(reader.read(file, LIMIT + 1, indicator));
        String branch = reader.branch(file);
        if (last != null && last.versions.equals(versions) && last.branch.equals(branch)) return last;
        return of(versions, versions.size() <= LIMIT + 1, branch);
    }

    public static GlossaryHistory of(List<TermHistory.Version> versions, boolean complete, String branch) {
        return new GlossaryHistory(List.copyOf(versions), GlossaryMarkdown.parse(versions.getFirst().markdown()),
                TermHistory.of(versions, complete), complete, branch);
    }

    /**
     * What the user should know about this history. {@code source} is the name of the source, or null when the file is
     * the source.
     */
    public String note(@Nullable String source) {
        List<String> notes = new ArrayList<>();
        if (committed() && !branch.isEmpty()) notes.add(Texts.get("history.note.branch", branch));
        if (!committed()) notes.add(Texts.get("detail.uncommitted"));
        if (committed() && source != null) notes.add(Texts.get("history.note.source", source));
        if (!complete) notes.add(Texts.get("history.note.limit", LIMIT));
        return String.join("\n", notes);
    }

    /** False when the file was never committed. All terms then appear as added before the commit. */
    public boolean committed() {
        return versions.size() > 1;
    }

    /** The id of a current term, or -1 when it cannot be found because the glossary changed after reading. */
    public int id(Term term) {
        return terms.indexOf(term);
    }

    /** The changes of one term, newest first. */
    public List<TermHistory.Change> of(int id) {
        return changes.stream().filter(change -> change.id() == id).toList();
    }
}
