package io.github.wssaidong.nacossync.sync;

/**
 * 每个服务一个状态(设计第 13 节):七种取值。
 */
public enum ServiceState {
    PENDING("pending"),
    SYNCED("synced"),
    EMPTY("empty"),
    DRAINING("draining"),
    DRAINED("drained"),
    ERROR("error"),
    UNCONFIGURED("unconfigured"),
    DISABLED("disabled");

    private final String code;

    ServiceState(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
