package io.github.wssaidong.nacossync.sync;

import java.util.List;

/**
 * 订阅按目标集群的状态明细(issue 27):一个复制目标(或主集群)一条流水线的快照。
 * 仅在订阅配置了复制规则时出现在状态接口里。
 */
public record TargetStatus(String cluster, String state, List<ServiceStatus> services) {}
