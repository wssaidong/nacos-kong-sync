package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.InstanceFilter;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.TargetTagRule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 期望状态计算(设计第 18 节 + issue 17、18):mcp-bridge 过滤、可配置 include/exclude、
 * 权重换算策略。纯函数,无状态。
 */
final class DesiredCalculator {

    private DesiredCalculator() {}

    record Desired(Map<String, Integer> weights, List<DesiredTarget> targets, String reason) {}

    /** 通过全部过滤且 ip/port 有效的候选实例,port 已按 vport 换算。 */
    private record Candidate(Instance instance, int port) {}

    private record Scan(List<Candidate> usable, boolean anyCandidate, boolean anyHealthy) {}

    static Desired compute(
            List<Instance> raw, String service, String upstream, Subscription subscription, Registry registry) {
        SyncPolicy policy = subscription.syncPolicy();
        InstanceFilter filter = policy == null ? null : policy.filters();
        boolean filtered = filter != null && !filter.isEmpty();
        Scan scan = scan(raw, filtered ? filter : null, registry.vport().resolvePort(service, upstream));
        return assemble(raw, scan, policy);
    }

    /** 只读集群的待写入数(issue 29 所在引擎复用):期望与实际的目标/权重/tags 差异计数。 */
    static int countPlannedChanges(List<DesiredTarget> desired, Map<String, Target> actual, boolean tagAware) {
        int count = 0;
        for (DesiredTarget wanted : desired) {
            Target existing = actual.get(wanted.target());
            boolean differs = existing == null
                    || existing.weight() != wanted.weight()
                    || (tagAware && existing != null && !existing.tags().equals(wanted.tags()));
            if (differs) {
                count++;
            }
        }
        for (String present : actual.keySet()) {
            if (!desired.stream().anyMatch(wanted -> wanted.target().equals(present))) {
                count++;
            }
        }
        return count;
    }

    private static Scan scan(List<Instance> raw, InstanceFilter filter, int vportPort) {
        List<Candidate> usable = new ArrayList<>();
        boolean anyCandidate = false;
        boolean anyHealthy = false;
        for (Instance instance : raw) {
            if (DiscoveryFilters.isMcpBridgeResource(instance)) {
                continue;
            }
            if (filter != null && !filter.accepts(instance)) {
                continue;
            }
            anyCandidate = true;
            if (!instance.healthy()) {
                continue;
            }
            anyHealthy = true;
            int port = vportPort > 0 ? vportPort : instance.port();
            if (!instance.enabled()
                    || instance.weight() <= 0
                    || port <= 0
                    || instance.ip() == null
                    || instance.ip().isBlank()) {
                continue;
            }
            usable.add(new Candidate(instance, port));
        }
        return new Scan(usable, anyCandidate, anyHealthy);
    }

    private static Desired assemble(List<Instance> raw, Scan scan, SyncPolicy policy) {
        if (scan.usable().isEmpty()) {
            return new Desired(Map.of(), List.of(), emptyReason(raw, scan.anyCandidate(), scan.anyHealthy()));
        }
        boolean allEqualWeights = scan.usable().stream()
                .allMatch(candidate -> Double.compare(
                                candidate.instance().weight(),
                                scan.usable().get(0).instance().weight())
                        == 0);
        TargetTagRule tagRule = policy == null ? null : policy.targetTags();
        boolean taggable = tagRule != null && !tagRule.isEmpty();
        Map<String, Integer> weights = new LinkedHashMap<>();
        Map<String, List<String>> tagsByAddress = new LinkedHashMap<>();
        for (Candidate candidate : scan.usable()) {
            String address = TargetAddresses.of(candidate.instance().ip(), candidate.port());
            weights.merge(address, kongWeight(policy, candidate.instance().weight(), allEqualWeights), Math::max);
            // 同地址多实例时取首个实例的 tags(地址级 tag 语义,不随权重合并变化)
            tagsByAddress.putIfAbsent(address, taggable ? tagRule.tagsFor(candidate.instance()) : List.of());
        }
        List<DesiredTarget> targets = new ArrayList<>();
        weights.forEach((target, weight) -> targets.add(new DesiredTarget(target, weight, tagsByAddress.get(target))));
        return new Desired(weights, targets, null);
    }

    private static String emptyReason(List<Instance> raw, boolean anyCandidate, boolean anyHealthy) {
        if (raw.isEmpty()) {
            return "no_instances";
        }
        if (!anyCandidate) {
            return "all_filtered";
        }
        if (!anyHealthy) {
            return "all_unhealthy";
        }
        return "all_disabled";
    }

    /**
     * 权重换算(issue 18):scale 按 Nacos 权重 ×100;raw 取整;normalize 在候选实例全等权时
     * 统一写 1(等权场景 1:1:1 与 100:100:100 相对语义一致),否则回退 scale;fixed 写固定权重。
     * 全部策略都夹在 1..65535。
     */
    static int kongWeight(SyncPolicy policy, double nacosWeight, boolean allEqualWeights) {
        double value;
        switch (policy.effectiveWeightStrategy()) {
            case "fixed" -> value = policy.effectiveFixedWeight();
            case "raw" -> value = Math.round(nacosWeight);
            case "normalize" -> value = allEqualWeights ? 1.0 : Math.round(nacosWeight * 100.0);
            default -> value = Math.round(nacosWeight * 100.0);
        }
        long scaled = Math.round(value);
        if (scaled < 1) {
            return 1;
        }
        if (scaled > 65535) {
            return 65535;
        }
        return (int) scaled;
    }
}
