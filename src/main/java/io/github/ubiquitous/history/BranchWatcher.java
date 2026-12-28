package io.github.ubiquitous.history;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.BranchChangeListener;
import org.jetbrains.annotations.NotNull;

/**
 * Reports branch switches, because the history can differ even when the glossary file is the same. Registered in
 * vcs.xml.
 */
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
