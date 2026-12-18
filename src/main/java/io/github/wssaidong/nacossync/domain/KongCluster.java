package io.github.wssaidong.nacossync.domain;

/**
 * 一个 Kong 集群的 Admin API 入口(设计第 6 节)。authHeader 和 secretEnv 都留空表示不鉴权。
 */
public record KongCluster(
        String name,
        String adminUrl,
        String authHeader,
        String secretEnv,
        int timeoutSec,
        boolean tlsInsecureSkipVerify,
        boolean readonly,
        String version) {}
