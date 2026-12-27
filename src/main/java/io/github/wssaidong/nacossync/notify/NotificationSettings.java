package io.github.wssaidong.nacossync.notify;

/**
 * 通知全局设置(issue 29):容量/超时/静默窗口,全部有缺省值,非法值回落缺省。
 */
public record NotificationSettings(int queueCapacity, int timeoutSec, int silentWindowSec) {

    public NotificationSettings {
        if (queueCapacity <= 0) {
            queueCapacity = 1024;
        }
        if (timeoutSec <= 0) {
            timeoutSec = 5;
        }
        if (silentWindowSec < 0) {
            silentWindowSec = 300;
        }
    }
}
