package io.github.wssaidong.nacossync.domain;

import io.github.wssaidong.nacossync.notify.AlertEventType;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;

/**
 * 一个告警 webhook 端点(issue 29):format 取 dingtalk|wecom|feishu|generic,缺省 generic;
 * events 缺省订阅全部触发器。
 */
public record WebhookEndpoint(String url, String format, List<String> events) {

    public static final List<String> FORMATS = List.of("dingtalk", "wecom", "feishu", "generic");

    public WebhookEndpoint {
        events = events == null ? List.of() : List.copyOf(events);
    }

    /** 规范化校验:非法取值抛 IllegalArgumentException,由 API 层转成 400。 */
    public WebhookEndpoint validated() {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("notifications[].url must not be blank");
        }
        try {
            URI parsed = new URI(url.trim());
            String scheme = parsed.getScheme() == null ? "" : parsed.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                throw new IllegalArgumentException("notifications[].url must be http(s), got [" + url + "]");
            }
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("notifications[].url is not a valid URL: " + url);
        }
        String effective = effectiveFormat();
        if (!FORMATS.contains(effective)) {
            throw new IllegalArgumentException(
                    "notifications[].format must be one of " + FORMATS + ", got [" + format + "]");
        }
        for (String event : events) {
            if (event == null
                    || event.isBlank()
                    || AlertEventType.ofCode(event.trim().toLowerCase(Locale.ROOT)) == null) {
                throw new IllegalArgumentException("notifications[].events contains unknown event [" + event
                        + "], known: " + AlertEventType.codes());
            }
        }
        return this;
    }

    public String effectiveFormat() {
        if (format == null || format.isBlank()) {
            return "generic";
        }
        return format.trim().toLowerCase(Locale.ROOT);
    }

    public boolean subscribes(AlertEventType type) {
        if (events.isEmpty()) {
            return true;
        }
        for (String event : events) {
            if (type.code().equals(event.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}
