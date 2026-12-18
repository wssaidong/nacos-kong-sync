package io.github.wssaidong.nacossync.sync;

/**
 * Kong 上当前的一条 target 记录。
 */
public record ActualTarget(String id, String target, int weight) {}
