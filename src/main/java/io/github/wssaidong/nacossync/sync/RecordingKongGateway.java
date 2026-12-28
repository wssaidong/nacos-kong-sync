package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.UpstreamInfo;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.github.wssaidong.nacossync.store.TargetEvent;
import io.github.wssaidong.nacossync.store.TargetEventRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * KongGateway 装饰器(gh-19):在 addTarget / setTargetWeight / removeTarget 成功返回后写事件,
 * 失败不写;写事件本身出错只打 WARN,绝不影响同步主流程。同时按操作类型累加
 * nks.targets.changes 计数(issue 47),与事件库无关——Kong 侧变更成功即落账。
 */
public class RecordingKongGateway implements KongGateway {

    private static final Logger LOGGER = LoggerFactory.getLogger(RecordingKongGateway.class);

    private final KongGateway delegate;
    private final TargetEventRepository events;
    private final SyncMetrics metrics;
    private final String subscription;
    private final String cluster;
    private final Map<String, String> serviceByUpstream;
    private final int maxRows;
    private final Map<String, Map<String, Target>> seenTargets = new ConcurrentHashMap<>();

    public RecordingKongGateway(
            KongGateway delegate,
            TargetEventRepository events,
            SyncMetrics metrics,
            String subscription,
            String cluster,
            Map<String, String> serviceToUpstream,
            int maxRows) {
        this.delegate = delegate;
        this.events = events;
        this.metrics = metrics;
        this.subscription = subscription;
        this.cluster = cluster;
        this.maxRows = maxRows;
        Map<String, String> reversed = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : serviceToUpstream.entrySet()) {
            reversed.put(entry.getValue(), entry.getKey());
        }
        this.serviceByUpstream = reversed;
    }

    @Override
    public boolean ensureUpstream(
            String name, UpstreamConfig config, String subscriptionName, boolean reconcileConfig) {
        return delegate.ensureUpstream(name, config, subscriptionName, reconcileConfig);
    }

    @Override
    public Map<String, Target> listTargets(String upstream) {
        Map<String, Target> targets = delegate.listTargets(upstream);
        seenTargets.put(upstream, new LinkedHashMap<>(targets));
        return targets;
    }

    @Override
    public void addTarget(String upstream, String target, int weight, List<String> tags) {
        delegate.addTarget(upstream, target, weight, tags);
        record("add", upstream, target, target, null, weight);
    }

    @Override
    public void setTargetWeight(String upstream, String targetId, int weight, List<String> tags) {
        delegate.setTargetWeight(upstream, targetId, weight, tags);
        Target seen = seenById(upstream, targetId);
        record(
                "patch",
                upstream,
                seen == null ? targetId : seen.target(),
                targetId,
                seen == null ? null : seen.weight(),
                weight);
    }

    @Override
    public void removeTarget(String upstream, String targetId) {
        delegate.removeTarget(upstream, targetId);
        Target seen = seenById(upstream, targetId);
        record(
                "remove",
                upstream,
                seen == null ? targetId : seen.target(),
                targetId,
                seen == null ? null : seen.weight(),
                null);
    }

    @Override
    public Optional<UpstreamInfo> findUpstream(String name) {
        return delegate.findUpstream(name);
    }

    @Override
    public void addUpstreamTags(String name, List<String> tags) {
        delegate.addUpstreamTags(name, tags);
    }

    private Target seenById(String upstream, String targetId) {
        Map<String, Target> targets = seenTargets.get(upstream);
        if (targets == null) {
            return null;
        }
        for (Target target : targets.values()) {
            if (target.id().equals(targetId)) {
                return target;
            }
        }
        return null;
    }

    @SuppressWarnings("IllegalCatch")
    private void record(
            String action, String upstream, String target, String targetId, Integer weightBefore, Integer weightAfter) {
        metrics.recordTargetChange(subscription, operationOf(action));
        try {
            events.insert(new TargetEvent(
                    0,
                    subscription,
                    serviceByUpstream.get(upstream),
                    upstream,
                    cluster,
                    action,
                    target,
                    targetId,
                    weightBefore,
                    weightAfter,
                    null));
            events.trim(maxRows);
        } catch (Exception e) {
            LOGGER.warn(
                    "record target event failed; subscription={} upstream={} action={} target={}",
                    subscription,
                    upstream,
                    action,
                    target,
                    e);
        }
    }

    /** Kong 动作 → 指标 operation 标签:add→added,patch→reweighted,remove→removed。 */
    private static String operationOf(String action) {
        return switch (action) {
            case "add" -> "added";
            case "patch" -> "reweighted";
            case "remove" -> "removed";
            default -> action;
        };
    }
}
