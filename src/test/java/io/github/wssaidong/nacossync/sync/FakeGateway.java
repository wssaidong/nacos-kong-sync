package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.UpstreamInfo;
import io.github.wssaidong.nacossync.kong.KongConflictException;
import io.github.wssaidong.nacossync.kong.KongNotFoundException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SyncEngineTest 用的假 Kong 网关:内存 target 表 + 读写记录,支持冲突、丢失等剧本。
 */
class FakeGateway implements KongGateway {

    final Map<String, Target> targets = new LinkedHashMap<>();
    final Map<String, Map<String, Target>> upstreamTargets = new ConcurrentHashMap<>();
    boolean isolatedTargets;
    final Map<String, Target> existingOnRefresh = new LinkedHashMap<>();
    final List<String> ensured = new CopyOnWriteArrayList<>();
    final List<Added> added = new CopyOnWriteArrayList<>();
    final List<Patched> patched = new CopyOnWriteArrayList<>();
    final List<Removed> removed = new CopyOnWriteArrayList<>();
    final List<String> events = new CopyOnWriteArrayList<>();
    final Map<String, List<String>> addedTags = new ConcurrentHashMap<>();
    final Map<String, List<String>> patchedTags = new ConcurrentHashMap<>();
    RuntimeException ensureFailure;
    boolean conflictOnce;
    int conflictTimes;
    int addAttempts;
    boolean patchGoneOnce;
    boolean nextDrift;
    int listCalls;

    @Override
    public boolean ensureUpstream(
            String name, UpstreamConfig config, String subscriptionName, boolean reconcileConfig) {
        if (ensureFailure != null) {
            throw ensureFailure;
        }
        ensured.add(name);
        return nextDrift;
    }

    @Override
    public Map<String, Target> listTargets(String upstream) {
        listCalls++;
        Map<String, Target> current = targetsFor(upstream);
        if (listCalls > 1 && !existingOnRefresh.isEmpty()) {
            current.clear();
            current.putAll(existingOnRefresh);
        }
        return new LinkedHashMap<>(current);
    }

    @Override
    public void addTarget(String upstream, String target, int weight, List<String> tags) {
        addAttempts++;
        if (conflictOnce && addAttempts == 1) {
            throw new KongConflictException("conflict");
        }
        if (conflictTimes > 0) {
            conflictTimes--;
            throw new KongConflictException("conflict");
        }
        events.add("add");
        added.add(new Added(upstream, target, weight));
        if (tags != null && !tags.isEmpty()) {
            addedTags.put(target, List.copyOf(tags));
        }
        List<String> safeTags = tags == null ? List.of() : tags;
        targetsFor(upstream).put(target, new Target("generated-" + added.size(), target, weight, safeTags));
    }

    @Override
    public void setTargetWeight(String upstream, String targetId, int weight, List<String> tags) {
        if (patchGoneOnce) {
            patchGoneOnce = false;
            targetsFor(upstream).entrySet().removeIf(e -> e.getValue().id().equals(targetId));
            throw new KongNotFoundException("gone " + targetId);
        }
        events.add("patch");
        patched.add(new Patched(upstream, targetId, weight));
        if (tags != null && !tags.isEmpty()) {
            patchedTags.put(targetId, List.copyOf(tags));
        }
        List<String> safeTags = tags == null ? List.of() : tags;
        for (Map.Entry<String, Target> entry : targetsFor(upstream).entrySet()) {
            if (entry.getValue().id().equals(targetId)) {
                entry.setValue(new Target(targetId, entry.getValue().target(), weight, safeTags));
            }
        }
    }

    @Override
    public void removeTarget(String upstream, String targetId) {
        events.add("remove");
        removed.add(new Removed(upstream, targetId));
        targetsFor(upstream).entrySet().removeIf(e -> e.getValue().id().equals(targetId));
    }

    @Override
    public Optional<UpstreamInfo> findUpstream(String name) {
        return Optional.empty();
    }

    @Override
    public void addUpstreamTags(String name, List<String> tags) {}

    Map<String, Target> targetsFor(String upstream) {
        if (!isolatedTargets) {
            return targets;
        }
        return upstreamTargets.computeIfAbsent(upstream, key -> new LinkedHashMap<>());
    }

    record Added(String upstream, String target, int weight) {}

    record Patched(String upstream, String targetId, int weight) {}

    record Removed(String upstream, String targetId) {}
}
