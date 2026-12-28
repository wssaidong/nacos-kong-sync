package io.github.wssaidong.nacossync.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/**
 * 告警通知全局配置(issue 29):缺省值、非法值回落与列表(索引式)绑定。
 */
class NotificationsPropertiesTest {

    private NksProperties.Notifications bind(java.util.Map<String, String> source) {
        NksProperties.Notifications notifications = new NksProperties.Notifications();
        MapConfigurationPropertySource map = new MapConfigurationPropertySource(source);
        new Binder(map).bind("nks.notifications", Bindable.ofInstance(notifications));
        return notifications;
    }

    @Test
    void defaultsWhenAbsent() {
        NksProperties.Notifications notifications = bind(java.util.Map.of());
        assertThat(notifications.getQueueCapacity()).isEqualTo(1024);
        assertThat(notifications.getTimeoutSec()).isEqualTo(5);
        assertThat(notifications.getSilentWindowSec()).isEqualTo(300);
        assertThat(notifications.getWebhooks()).isEmpty();
    }

    @Test
    void invalidValuesFallBackToDefaults() {
        NksProperties.Notifications notifications = bind(java.util.Map.of(
                "nks.notifications.queue-capacity", "0",
                "nks.notifications.timeout-sec", "-1",
                "nks.notifications.silent-window-sec", "-5"));
        assertThat(notifications.getQueueCapacity()).isEqualTo(1024);
        assertThat(notifications.getTimeoutSec()).isEqualTo(5);
        assertThat(notifications.getSilentWindowSec()).isEqualTo(300);
    }

    @Test
    void indexedWebhookListBinds() {
        NksProperties.Notifications notifications = bind(java.util.Map.of(
                "nks.notifications.silent-window-sec",
                "60",
                "nks.notifications.webhooks[0].url",
                "http://hook.example/ding",
                "nks.notifications.webhooks[0].format",
                "dingtalk",
                "nks.notifications.webhooks[0].events[0]",
                "sync_failed"));
        assertThat(notifications.getSilentWindowSec()).isEqualTo(60);
        List<io.github.wssaidong.nacossync.domain.WebhookEndpoint> webhooks = notifications.getWebhooks();
        assertThat(webhooks).hasSize(1);
        assertThat(webhooks.get(0).url()).isEqualTo("http://hook.example/ding");
        assertThat(webhooks.get(0).effectiveFormat()).isEqualTo("dingtalk");
        assertThat(webhooks.get(0).events()).containsExactly("sync_failed");
    }
}
