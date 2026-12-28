package io.github.wssaidong.nacossync.config;

import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 组件配置(设计第 13 节):全部可由环境变量覆盖。
 */
@ConfigurationProperties(prefix = "nks")
public class NksProperties {

    private String apiKey = "";
    private String dataDir = "./data";
    private String secretDir = "";
    private int listTtlSec = 60;
    private int maxTargetEvents = 10000;
    private final Notifications notifications = new Notifications();

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey;
    }

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir == null || dataDir.isBlank() ? "./data" : dataDir;
    }

    public String getSecretDir() {
        return secretDir;
    }

    public void setSecretDir(String secretDir) {
        this.secretDir = secretDir == null || secretDir.isBlank() ? "" : secretDir;
    }

    public int getListTtlSec() {
        return listTtlSec;
    }

    public void setListTtlSec(int listTtlSec) {
        this.listTtlSec = listTtlSec <= 0 ? 60 : listTtlSec;
    }

    public int getMaxTargetEvents() {
        return maxTargetEvents;
    }

    public void setMaxTargetEvents(int maxTargetEvents) {
        this.maxTargetEvents = maxTargetEvents <= 0 ? 10000 : maxTargetEvents;
    }

    public Notifications getNotifications() {
        return notifications;
    }

    /** 告警通知全局默认(issue 29):webhook 列表为订阅未配置 notifications 时的兜底。 */
    public static class Notifications {

        private int queueCapacity = 1024;
        private int timeoutSec = 5;
        private int silentWindowSec = 300;
        private List<WebhookEndpoint> webhooks = List.of();

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity <= 0 ? 1024 : queueCapacity;
        }

        public int getTimeoutSec() {
            return timeoutSec;
        }

        public void setTimeoutSec(int timeoutSec) {
            this.timeoutSec = timeoutSec <= 0 ? 5 : timeoutSec;
        }

        public int getSilentWindowSec() {
            return silentWindowSec;
        }

        public void setSilentWindowSec(int silentWindowSec) {
            this.silentWindowSec = silentWindowSec < 0 ? 300 : silentWindowSec;
        }

        public List<WebhookEndpoint> getWebhooks() {
            return webhooks;
        }

        public void setWebhooks(List<WebhookEndpoint> webhooks) {
            this.webhooks = webhooks == null ? List.of() : List.copyOf(webhooks);
        }
    }
}
