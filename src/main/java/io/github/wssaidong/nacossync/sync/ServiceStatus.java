package io.github.wssaidong.nacossync.sync;

import java.util.List;

/**
 * 状态接口里一个服务的快照(F8)。upstreamDriftAt 是最近一次检测到 upstream
 * 配置漂移并触发对账的时间(issue 12),null 表示未检测到过。
 */
public record ServiceStatus(
        String service,
        String upstream,
        String state,
        String reason,
        List<DesiredTarget> desired,
        List<ActualTarget> actual,
        String lastReconcileAt,
        String lastSuccessAt,
        String error,
        int pendingWrites,
        String upstreamDriftAt) {}
