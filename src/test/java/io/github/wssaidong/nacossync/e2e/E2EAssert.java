package io.github.wssaidong.nacossync.e2e;

import java.time.Duration;

/**
 * 轮询等待断言:端到端同步是异步的,禁止用固定 sleep 猜测完成时间。
 */
final class E2EAssert {

    private E2EAssert() {}

    @SuppressWarnings("IllegalCatch")
    static void until(String description, Duration timeout, Check condition) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        Exception last = null;
        while (System.nanoTime() < deadline) {
            try {
                if (condition.ok()) {
                    return;
                }
            } catch (Exception e) {
                last = e;
            }
            Thread.sleep(100);
        }
        if (last != null) {
            throw new AssertionError("timed out waiting for: " + description + " (last error: " + last + ")", last);
        }
        throw new AssertionError("timed out waiting for: " + description);
    }

    @FunctionalInterface
    interface Check {
        boolean ok() throws Exception;
    }
}
