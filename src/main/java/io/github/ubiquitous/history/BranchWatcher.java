package io.github.ubiquitous.history;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.BranchChangeListener;
import org.jetbrains.annotations.NotNull;

/** 브랜치를 바꾸면 사전 파일이 그대로여도 이력은 달라질 수 있으므로 알린다. vcs.xml에서 등록한다. */
final class BranchWatcher implements BranchChangeListener {

    private final Project project;

    BranchWatcher(Project project) {
        this.project = project;
    }

    @Override
    public void branchWillChange(@NotNull String branch) {
    }

    @Override
    public void branchHasChanged(@NotNull String branch) {
        project.getMessageBus().syncPublisher(VersionReader.BRANCH_CHANGED).run();
    }
}
