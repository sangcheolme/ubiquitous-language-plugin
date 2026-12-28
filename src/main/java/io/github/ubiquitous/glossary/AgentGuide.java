package io.github.ubiquitous.glossary;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Adds a sentence to the instruction files of coding agents that tells them to use the glossary tools. Even with the
 * tools connected, agents rarely call them without an instruction.
 */
public final class AgentGuide {

    private static final String MARK = "find_glossary_terms";
    private static final String CLAUDE = "CLAUDE.md";
    private static final String AGENTS = "AGENTS.md";

    /** {@code recommended} says whether the file is selected at first. */
    public record Target(String file, String agents, boolean exists, boolean added, boolean recommended) {
    }

    private AgentGuide() {
    }

    public static String text() {
        return Texts.get("guide.text");
    }

    public static List<Target> targets(Project project) {
        String claude = read(project, CLAUDE), agents = read(project, AGENTS);
        boolean none = claude == null && agents == null;
        // When CLAUDE.md imports AGENTS.md, adding to AGENTS.md alone covers both
        boolean imported = claude != null && claude.contains("@" + AGENTS);
        boolean agentsAdded = agents != null && agents.contains(MARK);
        boolean claudeAdded = claude != null && claude.contains(MARK) || imported && agentsAdded;
        return List.of(
                new Target(CLAUDE, "Claude Code", claude != null, claudeAdded,
                        !claudeAdded && !imported && (none || claude != null)),
                new Target(AGENTS, Texts.get("guide.codex"), agents != null, agentsAdded,
                        !agentsAdded && (none || agents != null || imported)));
    }

    /** Call this on the EDT. Skips files that already have the instruction and returns the files that were changed. */
    public static List<String> add(Project project, List<String> files) throws IOException {
        List<String> changed = new ArrayList<>();
        VirtualFile folder = ProjectUtil.guessProjectDir(project);
        List<VirtualFile> existing = folder == null ? List.of() : files.stream().map(folder::findChild).filter(Objects::nonNull).toList();
        // Editing a read-only document throws an unchecked exception
        ReadonlyStatusHandler.OperationStatus status = ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(existing);
        if (status.hasReadonlyFiles()) {
            throw new IOException(Texts.get("error.read.only", status.getReadonlyFiles()[0].getPresentableUrl()));
        }
        WriteCommandAction.writeCommandAction(project).withName(Texts.get("guide.title")).run(() -> {
            VirtualFile root = ProjectUtil.guessProjectDir(project);
            if (root == null) throw new IOException(Texts.get("error.no.root"));
            for (String name : files) {
                VirtualFile file = root.findChild(name);
                if (file == null) file = root.createChildData(AgentGuide.class, name);
                Document document = FileDocumentManager.getInstance().getDocument(file);
                if (document == null) throw new IOException(Texts.get("error.open", file.getPath()));
                if (document.getText().contains(MARK)) continue;
                String before = document.getText().stripTrailing();
                document.setText(before.isEmpty() ? text() : before + "\n\n" + text());
                FileDocumentManager.getInstance().saveDocument(document);
                changed.add(name);
            }
        });
        return changed;
    }

    private static @Nullable String read(Project project, String name) {
        return ReadAction.computeBlocking(() -> {
            VirtualFile root = ProjectUtil.guessProjectDir(project);
            VirtualFile file = root == null ? null : root.findChild(name);
            Document document = file == null ? null : FileDocumentManager.getInstance().getDocument(file);
            return document == null ? null : document.getText();
        });
    }
}
