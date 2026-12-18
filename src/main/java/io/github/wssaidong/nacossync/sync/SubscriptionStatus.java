package io.github.wssaidong.nacossync.sync;

import java.util.List;

/**
 * 订阅级状态:全部 synced 才是 synced,否则取最坏的那个(设计第 7 节)。
 */
public record SubscriptionStatus(String name, String state, List<ServiceStatus> services) {}
