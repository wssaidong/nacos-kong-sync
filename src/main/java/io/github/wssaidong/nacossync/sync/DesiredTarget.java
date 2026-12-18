package io.github.wssaidong.nacossync.sync;

/**
 * 期望写入 Kong 的一个 target(地址已归一化,权重已换算)。
 */
public record DesiredTarget(String target, int weight) {}
