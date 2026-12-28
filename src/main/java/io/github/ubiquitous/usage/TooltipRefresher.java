package io.github.ubiquitous.usage;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import io.github.ubiquitous.glossary.GlossaryService;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/** Updates the term descriptions in open code when the glossary changes. */
public final class TooltipRefresher implements BulkFileListener {

    private final Project project;

    public TooltipRefresher(Project project) {
        this.project = project;
    }

    @Override
    public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
        if (events.stream().noneMatch(event -> event.getPath().endsWith(".md"))) return;
        ApplicationManager.getApplication().invokeLater(() -> {
            var file = GlossaryService.getInstance(project).findFile();
            // When the glossary was deleted the file is null, and the descriptions must go then too
            if (file == null || events.stream().anyMatch(event -> event.getPath().equals(file.getPath()))) {
                DaemonCodeAnalyzer.getInstance(project).restart("glossary changed");
            }
        }, project.getDisposed());
    }
}
