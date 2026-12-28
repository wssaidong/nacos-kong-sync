package io.github.wssaidong.nacossync.config;

import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.github.wssaidong.nacossync.notify.AlertNotifier;
import io.github.wssaidong.nacossync.notify.HttpWebhookSender;
import io.github.wssaidong.nacossync.notify.NotificationSettings;
import io.github.wssaidong.nacossync.notify.NotificationTargets;
import io.github.wssaidong.nacossync.notify.QueuedAlertNotifier;
import io.github.wssaidong.nacossync.registry.NacosNotifierFactory;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import io.github.wssaidong.nacossync.store.SubscriptionRepository;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 共享基础设施 bean。
 */
@Configuration
public class AppBeansConfig {

    @Bean
    public SecretLookup secretLookup(NksProperties properties) {
        return new SecretLookup(name -> System.getenv(name), () -> {
            String dir = properties.getSecretDir();
            if (dir == null || dir.isBlank()) {
                return System.getenv("NKS_SECRET_DIR");
            }
            return dir;
        });
    }

    @Bean
    public NacosNotifierFactory nacosNotifierFactory(NksProperties properties) {
        return new NacosNotifierFactory(properties.getDataDir());
    }

    @Bean
    public AlertNotifier alertNotifier(
            NksProperties properties, SubscriptionRepository subscriptions, SyncMetrics metrics) {
        NksProperties.Notifications config = properties.getNotifications();
        List<WebhookEndpoint> global =
                config.getWebhooks().stream().map(WebhookEndpoint::validated).toList();
        NotificationSettings settings = new NotificationSettings(
                config.getQueueCapacity(), config.getTimeoutSec(), config.getSilentWindowSec());
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                settings,
                name -> {
                    List<WebhookEndpoint> subscriptionLevel = subscriptions
                            .findByName(name)
                            .map(Subscription::notifications)
                            .orElse(List.of());
                    return NotificationTargets.resolve(subscriptionLevel, global);
                },
                new HttpWebhookSender(config.getTimeoutSec()));
        metrics.bindNotifications(notifier);
        return notifier;
    }
}
