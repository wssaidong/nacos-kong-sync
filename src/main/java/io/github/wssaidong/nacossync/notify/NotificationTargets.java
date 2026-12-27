package io.github.wssaidong.nacossync.notify;

import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import java.util.List;

/**
 * webhook 列表解析(issue 29 ADR):订阅级优先,订阅级未配置时回落全局默认。
 */
public final class NotificationTargets {

    private NotificationTargets() {}

    public static List<WebhookEndpoint> resolve(
            List<WebhookEndpoint> subscriptionLevel, List<WebhookEndpoint> globalDefaults) {
        return subscriptionLevel == null || subscriptionLevel.isEmpty() ? globalDefaults : subscriptionLevel;
    }
}
