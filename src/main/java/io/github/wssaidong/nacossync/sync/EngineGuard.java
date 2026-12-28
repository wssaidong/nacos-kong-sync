package io.github.wssaidong.nacossync.sync;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 引擎意外停机守卫(issue 29):逃逸异常视为引擎死亡,发一次 engine_stopped 后原样抛出;
 * shutdownNow 的中断属正常关闭,不触发。
 */
final class EngineGuard {

    private final EngineAlerts alerts;
    private final AtomicBoolean fired = new AtomicBoolean();

    EngineGuard(EngineAlerts alerts) {
        this.alerts = alerts;
    }

    @SuppressWarnings("IllegalCatch")
    Runnable wrap(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException | Error error) {
                if (error instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return;
                }
                fire(error);
                throw error;
            }
        };
    }

    Thread daemonThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler(handler());
        return thread;
    }

    Thread.UncaughtExceptionHandler handler() {
        return (thread, error) -> {
            if (error instanceof InterruptedException) {
                return;
            }
            fire(error);
        };
    }

    private void fire(Throwable error) {
        if (fired.compareAndSet(false, true)) {
            alerts.engineStopped(error);
        }
    }
}
