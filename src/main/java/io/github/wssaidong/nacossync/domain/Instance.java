package io.github.wssaidong.nacossync.domain;

/**
 * Nacos 返回的原始实例,不过滤(设计第 18 节:过滤规则放在同步器里)。
 */
public record Instance(String ip, int port, double weight, boolean healthy, boolean enabled) {}
