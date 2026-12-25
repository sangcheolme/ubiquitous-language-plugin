package io.github.ubiquitous.usage;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import io.github.ubiquitous.glossary.GlossaryService;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/** 사전이 바뀌면 열려 있는 코드의 용어 설명도 새로 만든다. */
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
            // 사전이 지워졌으면 file이 null이고, 이때도 설명을 없애야 한다
            if (file == null || events.stream().anyMatch(event -> event.getPath().equals(file.getPath()))) {
                DaemonCodeAnalyzer.getInstance(project).restart("glossary changed");
            }
        }, project.getDisposed());
    }
}
