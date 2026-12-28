package io.github.ubiquitous.history;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.messages.Topic;

import java.io.IOException;
import java.util.List;

/**
 * Reads earlier versions of a file from version control. This service does not exist in an IDE without the version
 * control plugin.
 */
public interface VersionReader {

    /** Reports that the branch was switched in the IDE. It may not be on the EDT. */
    Topic<Runnable> BRANCH_CHANGED = Topic.create("Ubiquitous Language branch", Runnable.class);

    /**
     * Reads up to {@code limit} versions, newest first. Empty when nothing was committed. Call this in the background.
     */
    List<TermHistory.Version> read(VirtualFile file, int limit, ProgressIndicator indicator) throws IOException;

    /**
     * The current branch, which the history is read from. A commit hash when not on a branch, or empty when unknown.
     */
    String branch(VirtualFile file);

    /** Shows a commit in the IDE's Git Log. Call this on the EDT. */
    void open(VirtualFile file, String revision);
}
