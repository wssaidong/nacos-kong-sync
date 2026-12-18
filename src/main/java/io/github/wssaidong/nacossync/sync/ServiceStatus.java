package io.github.wssaidong.nacossync.sync;

import java.util.List;

/**
 * 状态接口里一个服务的快照(F8)。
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
        int pendingWrites) {}
