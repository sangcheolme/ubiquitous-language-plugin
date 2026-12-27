package io.github.ubiquitous.source;

import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ThrowableComputable;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/** 설정 창처럼 다른 창이 떠 있을 때도 그 위에 진행 창을 띄우고 백그라운드에서 실행한다. */
public final class ModalWork {

    private ModalWork() {
    }

    /** 사용자가 취소하면 false다. EDT에서 부른다. */
    public static boolean run(@Nullable Project project, @Nullable JComponent parent, String title, ThrowableComputable<?, IOException> work) throws IOException {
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
