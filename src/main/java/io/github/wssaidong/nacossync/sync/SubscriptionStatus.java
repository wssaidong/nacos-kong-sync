package io.github.wssaidong.nacossync.sync;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * 订阅级状态:全部 synced 才是 synced,否则取最坏的那个(设计第 7 节)。
 * targets 为按目标集群的明细(issue 27);无复制规则的订阅为 null,序列化时省略,
 * 保证响应结构与既有版本完全一致。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SubscriptionStatus(String name, String state, List<ServiceStatus> services, List<TargetStatus> targets) {

    public SubscriptionStatus(String name, String state, List<ServiceStatus> services) {
        this(name, state, services, null);
    }
}
