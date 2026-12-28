package io.github.wssaidong.nacossync.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.kong.KongConflictException;
import io.github.wssaidong.nacossync.kong.KongNotFoundException;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.github.wssaidong.nacossync.store.TargetEvent;
import io.github.wssaidong.nacossync.store.TargetEventRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * RecordingKongGateway 的记录行为:三种动作记事件、失败不记、写事件失败不影响主流程(gh-19);
 * target 变更计数按 operation 分组(issue 47)。
 */
class RecordingKongGatewayTest {

    private final FakeGateway delegate = new FakeGateway();
    private final StubRepository events = new StubRepository();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final SyncMetrics metrics = new SyncMetrics(meterRegistry);

    @Test
    void recordsAddPatchAndRemoveWithWeights() {
        RecordingKongGateway gateway = gateway(Map.of("demo-svc", "upstream-a"));
        delegate.targets.put("10.0.0.1:80", new Target("t1", "10.0.0.1:80", 10, List.of()));
        gateway.listTargets("upstream-a");

        gateway.addTarget("upstream-a", "10.0.0.2:80", 5, List.of());
        gateway.setTargetWeight("upstream-a", "t1", 7, List.of());
        gateway.removeTarget("upstream-a", "t1");

        assertThat(delegate.added).hasSize(1);
        assertThat(delegate.patched).hasSize(1);
        assertThat(delegate.removed).hasSize(1);
        assertThat(events.inserted).hasSize(3);
        assertThat(events.trimCalls).isEqualTo(3);
        assertThat(events.trimArg).isEqualTo(200);

        TargetEvent add = events.inserted.get(0);
        assertThat(add.subscription()).isEqualTo("sub-a");
        assertThat(add.service()).isEqualTo("demo-svc");
        assertThat(add.upstream()).isEqualTo("upstream-a");
        assertThat(add.action()).isEqualTo("add");
        assertThat(add.target()).isEqualTo("10.0.0.2:80");
        assertThat(add.weightBefore()).isNull();
        assertThat(add.weightAfter()).isEqualTo(5);

        TargetEvent patch = events.inserted.get(1);
        assertThat(patch.action()).isEqualTo("patch");
        assertThat(patch.target()).isEqualTo("10.0.0.1:80");
        assertThat(patch.targetId()).isEqualTo("t1");
        assertThat(patch.weightBefore()).isEqualTo(10);
        assertThat(patch.weightAfter()).isEqualTo(7);

        TargetEvent remove = events.inserted.get(2);
        assertThat(remove.action()).isEqualTo("remove");
        assertThat(remove.target()).isEqualTo("10.0.0.1:80");
        assertThat(remove.weightBefore()).isEqualTo(10);
        assertThat(remove.weightAfter()).isNull();
    }

    @Test
    void unknownUpstreamWritesNullServiceAndUnknownTargetIdFallsBack() {
        RecordingKongGateway gateway = gateway(Map.of());
        gateway.addTarget("other-upstream", "10.0.0.9:80", 1, List.of());
        gateway.setTargetWeight("other-upstream", "missing-id", 3, List.of());

        assertThat(events.inserted).hasSize(2);
        assertThat(events.inserted.get(0).service()).isNull();
        assertThat(events.inserted.get(1).service()).isNull();
        assertThat(events.inserted.get(1).target()).isEqualTo("missing-id");
        assertThat(events.inserted.get(1).weightBefore()).isNull();
    }

    @Test
    void countsTargetChangesByOperation() {
        RecordingKongGateway gateway = gateway(Map.of("demo-svc", "upstream-a"));
        delegate.targets.put("10.0.0.1:80", new Target("t1", "10.0.0.1:80", 10, List.of()));
        gateway.listTargets("upstream-a");

        gateway.addTarget("upstream-a", "10.0.0.2:80", 5, List.of());
        gateway.setTargetWeight("upstream-a", "t1", 7, List.of());
        gateway.removeTarget("upstream-a", "t1");

        assertThat(targetChangeCount("added")).isEqualTo(1);
        assertThat(targetChangeCount("reweighted")).isEqualTo(1);
        assertThat(targetChangeCount("removed")).isEqualTo(1);
    }

    @Test
    void delegateFailureRecordsNothing() {
        RecordingKongGateway gateway = gateway(Map.of("demo-svc", "upstream-a"));
        delegate.conflictOnce = true;
        assertThatThrownBy(() -> gateway.addTarget("upstream-a", "10.0.0.2:80", 5, List.of()))
                .isInstanceOf(KongConflictException.class);
        delegate.patchGoneOnce = true;
        assertThatThrownBy(() -> gateway.setTargetWeight("upstream-a", "t1", 7, List.of()))
                .isInstanceOf(KongNotFoundException.class);

        assertThat(events.inserted).isEmpty();
        assertThat(events.trimCalls).isZero();
        assertThat(meterRegistry.find("nks.targets.changes").meters()).isEmpty();

        gateway.addTarget("upstream-a", "10.0.0.2:80", 5, List.of());
        assertThat(delegate.added).hasSize(1);
        assertThat(events.inserted).hasSize(1);
        assertThat(targetChangeCount("added")).isEqualTo(1);
    }

    @Test
    void repositoryFailureDoesNotBreakSync() {
        RecordingKongGateway gateway = gateway(Map.of("demo-svc", "upstream-a"));
        events.fail = true;

        assertThatCode(() -> gateway.addTarget("upstream-a", "10.0.0.2:80", 5, List.of()))
                .doesNotThrowAnyException();
        assertThatCode(() -> gateway.removeTarget("upstream-a", "t9")).doesNotThrowAnyException();

        assertThat(delegate.added).hasSize(1);
        assertThat(delegate.removed).hasSize(1);
        assertThat(events.inserted).isEmpty();
        // 事件库失败不影响主流程,但 Kong 侧变更计数照常落账(issue 47)
        assertThat(targetChangeCount("added")).isEqualTo(1);
        assertThat(targetChangeCount("removed")).isEqualTo(1);
    }

    private double targetChangeCount(String operation) {
        return meterRegistry
                .get("nks.targets.changes")
                .tag("operation", operation)
                .counter()
                .count();
    }

    private RecordingKongGateway gateway(Map<String, String> serviceToUpstream) {
        return new RecordingKongGateway(delegate, events, metrics, "sub-a", "kong-a", serviceToUpstream, 200);
    }

    static class StubRepository extends TargetEventRepository {

        final List<TargetEvent> inserted = new ArrayList<>();
        int trimCalls;
        int trimArg;
        boolean fail;

        StubRepository() {
            super(new JdbcTemplate());
        }

        @Override
        public void insert(TargetEvent event) {
            if (fail) {
                throw new IllegalStateException("event store down");
            }
            inserted.add(event);
        }

        @Override
        public void trim(int maxRows) {
            if (fail) {
                throw new IllegalStateException("event store down");
            }
            trimCalls++;
            trimArg = maxRows;
        }
    }
}
