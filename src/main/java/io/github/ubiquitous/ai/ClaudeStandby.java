package io.github.ubiquitous.ai;

import com.intellij.execution.ExecutionException;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** 다음 이름 추천에 쓸 claude 프로세스를 IDE 전체에서 하나만 켜 둔다. 입력을 보내기 전에는 사용량을 쓰지 않는다. */
@Service(Service.Level.APP)
public final class ClaudeStandby implements Disposable {

    private static final Logger LOG = Logger.getInstance(ClaudeStandby.class);
    /** 대기 중에도 메모리를 240MB쯤 쓰므로 오래 쓰지 않으면 끈다. */
    private static final int IDLE_MINUTES = 30;

    private ClaudeSession session;
    private ClaudeSession.Spec spec;
    private ScheduledFuture<?> expiry;
    private boolean disposed;

    static ClaudeStandby getInstance() {
        return ApplicationManager.getApplication().getService(ClaudeStandby.class);
    }

    /** 켜 둔 프로세스를 꺼내 준다. 없거나 설정이 바뀌었으면 null이다. */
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
            // 미리 켜 두기는 속도를 위한 것이다. 오류는 실제로 추천을 요청할 때 알린다
            LOG.info("claude를 미리 켜지 못했다: " + e.getMessage());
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
