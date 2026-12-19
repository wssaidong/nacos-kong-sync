package io.github.wssaidong.nacossync.domain;

import java.util.List;

/**
 * 一个 Nacos 集群。version 可以被探测结果写回(只改内存,数据库归管理面阶段)。
 */
public final class Registry {

    private final String name;
    private final List<String> addresses;
    private final RegistryTransport transport;
    private final int pollIntervalSec;
    private final String username;
    private final String secretEnv;
    private final String contextPath;
    private final int timeoutSec;
    private final boolean tlsInsecureSkipVerify;
    private final Vport vport;
    private volatile String version;

    public Registry(
            String name,
            List<String> addresses,
            String version,
            RegistryTransport transport,
            int pollIntervalSec,
            String username,
            String secretEnv,
            String contextPath,
            int timeoutSec,
            boolean tlsInsecureSkipVerify) {
        this(
                name,
                addresses,
                version,
                transport,
                pollIntervalSec,
                username,
                secretEnv,
                contextPath,
                timeoutSec,
                tlsInsecureSkipVerify,
                Vport.NONE);
    }

    public Registry(
            String name,
            List<String> addresses,
            String version,
            RegistryTransport transport,
            int pollIntervalSec,
            String username,
            String secretEnv,
            String contextPath,
            int timeoutSec,
            boolean tlsInsecureSkipVerify,
            Vport vport) {
        this.name = name;
        this.addresses = List.copyOf(addresses);
        this.version = version;
        this.transport = transport;
        this.pollIntervalSec = pollIntervalSec;
        this.username = username;
        this.secretEnv = secretEnv;
        this.contextPath = contextPath == null || contextPath.isBlank() ? "/nacos" : contextPath;
        this.timeoutSec = timeoutSec;
        this.tlsInsecureSkipVerify = tlsInsecureSkipVerify;
        this.vport = vport == null ? Vport.NONE : vport;
    }

    public String name() {
        return name;
    }

    public List<String> addresses() {
        return addresses;
    }

    public String version() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public RegistryTransport transport() {
        return transport;
    }

    public int pollIntervalSec() {
        return pollIntervalSec;
    }

    public String username() {
        return username;
    }

    public String secretEnv() {
        return secretEnv;
    }

    public String contextPath() {
        return contextPath;
    }

    public int timeoutSec() {
        return timeoutSec;
    }

    public boolean tlsInsecureSkipVerify() {
        return tlsInsecureSkipVerify;
    }

    public Vport vport() {
        return vport;
    }

    /**
     * 实际使用的变化通知通道:显式指定的优先;auto 时 1.x 轮询,2.x/3.x 推送。
     */
    public String effectiveTransport() {
        if (transport == RegistryTransport.POLL) {
            return "poll";
        }
        if (transport == RegistryTransport.PUSH) {
            return "push";
        }
        return "1.x".equals(version) ? "poll" : "push";
    }
}
