package io.github.ubiquitous.source;

import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ThrowableComputable;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/** Runs in the background with a progress window that opens even above other windows, such as the settings. */
public final class ModalWork {

    private ModalWork() {
    }

    /** Returns false when the user cancels. Call this on the EDT. */
    public static boolean run(@Nullable Project project, @Nullable JComponent parent, String title,
            ThrowableComputable<?, IOException> work) throws IOException {
        AtomicReference<IOException> failure = new AtomicReference<>();
        boolean finished = ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
            try {
                work.compute();
            } catch (IOException e) {
                failure.set(e);
            }
        }, title, true, project, parent);
        if (failure.get() != null) throw failure.get();
        return finished;
    }
}
