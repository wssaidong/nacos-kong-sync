package io.github.wssaidong.nacossync.sync;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 一个服务的对账运行时状态(SyncEngine 持有,字段包内直接访问,按服务串行锁保护)。
 */
final class ServiceRuntime {

    final String service;
    final String upstream;
    final ReentrantLock lock = new ReentrantLock();
    ServiceState state = ServiceState.PENDING;
    String reason;
    List<DesiredTarget> desired = List.of();
    List<ActualTarget> actual = List.of();
    Instant lastReconcileAt;
    Instant lastSuccessAt;
    String error;
    int pendingWrites;
    int consecutiveWrites;
    int backoffAttempt;
    boolean drained;
    long emptyFirstSeen = -1;
    long emptyConfirmed = -1;
    long drainStartedAt = -1;
    Instant lastUpstreamDriftAt;
    int consecutiveFailures;
    boolean desiredSeen;
    boolean clearedNotified;

    ServiceRuntime(String service, String upstream) {
        this.service = service;
        this.upstream = upstream;
    }

    ServiceStatus snapshot() {
        return new ServiceStatus(
                service,
                upstream,
                state.code(),
                reason,
                List.copyOf(desired),
                List.copyOf(actual),
                lastReconcileAt == null ? null : lastReconcileAt.toString(),
                lastSuccessAt == null ? null : lastSuccessAt.toString(),
                error,
                pendingWrites,
                lastUpstreamDriftAt == null ? null : lastUpstreamDriftAt.toString());
    }
}
