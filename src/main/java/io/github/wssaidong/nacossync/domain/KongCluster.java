package io.github.wssaidong.nacossync.domain;

/**
 * 一个 Kong 集群的 Admin API 入口(设计第 6 节)。authHeader 和 secretEnv 都留空表示不鉴权。
 * workspace 为空表示 default workspace,非空时 Admin API 路径加 /{workspace} 前缀(Kong Enterprise)。
 */
public record KongCluster(
        String name,
        String adminUrl,
        String authHeader,
        String secretEnv,
        int timeoutSec,
        boolean tlsInsecureSkipVerify,
        boolean readonly,
        String version,
        String workspace) {

    public KongCluster {
        if (workspace != null && workspace.isBlank()) {
            workspace = null;
        }
    }

    public KongCluster(
            String name,
            String adminUrl,
            String authHeader,
            String secretEnv,
            int timeoutSec,
            boolean tlsInsecureSkipVerify,
            boolean readonly,
            String version) {
        this(name, adminUrl, authHeader, secretEnv, timeoutSec, tlsInsecureSkipVerify, readonly, version, null);
    }
}
