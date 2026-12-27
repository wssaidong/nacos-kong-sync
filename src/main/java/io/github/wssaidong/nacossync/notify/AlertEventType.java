package io.github.wssaidong.nacossync.notify;

import java.util.Arrays;
import java.util.List;

/**
 * 告警事件类型(issue 29):code 即出站 payload 里的 event 字段,severity 决定卡片颜色。
 */
public enum AlertEventType {
    SYNC_FAILED("sync_failed", "warning", "同步连续失败"),

    SYNC_RECOVERED("sync_recovered", "info", "同步已恢复"),

    ALL_INSTANCES_CLEARED("all_instances_cleared", "warning", "期望实例清空"),

    DRAIN_TIMEOUT("drain_timeout", "warning", "摘流超时"),

    DRIFT_UNRECONCILED("drift_unreconciled", "warning", "漂移未收敛"),

    ENGINE_STOPPED("engine_stopped", "critical", "引擎停机"),

    KONG_UNREACHABLE("kong_unreachable", "critical", "Kong 不可达");

    private final String code;
    private final String severity;
    private final String label;

    AlertEventType(String code, String severity, String label) {
        this.code = code;
        this.severity = severity;
        this.label = label;
    }

    public String code() {
        return code;
    }

    public String severity() {
        return severity;
    }

    public String label() {
        return label;
    }

    public static AlertEventType ofCode(String code) {
        for (AlertEventType type : values()) {
            if (type.code.equals(code)) {
                return type;
            }
        }
        return null;
    }

    public static List<String> codes() {
        return Arrays.stream(values()).map(AlertEventType::code).toList();
    }
}
