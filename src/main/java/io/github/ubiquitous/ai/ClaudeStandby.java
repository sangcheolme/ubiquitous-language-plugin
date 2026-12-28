package io.github.ubiquitous.ai;

import com.intellij.execution.ExecutionException;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Keeps one claude process ready for the next name suggestion, for the whole IDE. It uses no quota until input is sent.
 */
@Service(Service.Level.APP)
public final class ClaudeStandby implements Disposable {

    private static final Logger LOG = Logger.getInstance(ClaudeStandby.class);
    /** A waiting process takes about 240 MB of memory, so it is stopped after a long idle time. */
    private static final int IDLE_MINUTES = 30;

    private ClaudeSession session;
    private ClaudeSession.Spec spec;
    private ScheduledFuture<?> expiry;
    private boolean disposed;

    static ClaudeStandby getInstance() {
        return ApplicationManager.getApplication().getService(ClaudeStandby.class);
    }

    /** Takes the waiting process, or returns null when there is none or the settings have changed. */
    synchronized ClaudeSession take(ClaudeSession.Spec wanted) {
        ClaudeSession taken = session != null && session.isAlive() && wanted.equals(spec) ? session : null;
        if (taken == null) stop();
        session = null;
        cancelExpiry();
        return taken;
    }

    synchronized void prepare(ClaudeSession.Spec wanted) {
        if (disposed || session != null && session.isAlive() && wanted.equals(spec)) return;
        stop();
        try {
            session = ClaudeSession.start(wanted);
            spec = wanted;
            expiry = AppExecutorUtil.getAppScheduledExecutorService().schedule(this::stop, IDLE_MINUTES, TimeUnit.MINUTES);
        } catch (ExecutionException e) {
            // Starting early is only for speed. Errors are reported when a suggestion is actually requested
            LOG.info("Could not start claude in advance: " + e.getMessage());
        }
    }

    synchronized void stop() {
        cancelExpiry();
        if (session != null) session.close();
        session = null;
    }

    private void cancelExpiry() {
        if (expiry != null) expiry.cancel(false);
        expiry = null;
    }

    @Override
    public synchronized void dispose() {
        disposed = true;
        stop();
    }
}
