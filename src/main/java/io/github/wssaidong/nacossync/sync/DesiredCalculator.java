package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.CanaryPolicy;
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
        CanaryPolicy canary = policy == null ? null : policy.canary();
        boolean canaryConfigured = canary != null && canary.configured();
        TargetTagRule tagRule = policy == null ? null : policy.targetTags();
        boolean taggable = tagRule != null && !tagRule.isEmpty();
        // 地址归属与 tags 都取首个候选(同地址首实例语义);灰度判定同样按地址归属
        Map<String, Boolean> grayByAddress = new LinkedHashMap<>();
        Map<String, List<String>> tagsByAddress = new LinkedHashMap<>();
        List<Candidate> baseCandidates = new ArrayList<>();
        List<Candidate> grayCandidates = new ArrayList<>();
        for (Candidate candidate : scan.usable()) {
            String address = TargetAddresses.of(candidate.instance().ip(), candidate.port());
            boolean gray = grayByAddress.computeIfAbsent(
                    address, key -> canaryConfigured && canary.matches(candidate.instance()));
            (gray ? grayCandidates : baseCandidates).add(candidate);
            tagsByAddress.putIfAbsent(address, taggable ? tagRule.tagsFor(candidate.instance()) : List.of());
        }
        boolean canaryActive = canaryConfigured && !baseCandidates.isEmpty() && !grayCandidates.isEmpty();
        if (canaryConfigured && !canaryActive) {
            // 空灰度组自动全量回落 base,全灰度等价全量发布:不分组、不缩放,行为与未配置一致(无 503)
            baseCandidates.addAll(grayCandidates);
            grayCandidates.clear();
        }
        Map<String, Integer> baseWeights = groupWeights(policy, baseCandidates);
        Map<String, Integer> grayWeights = groupWeights(policy, grayCandidates);
        if (canaryActive) {
            applyCanaryRatio(canary, baseWeights, grayWeights);
        }
        Map<String, Integer> weights = new LinkedHashMap<>(baseWeights);
        weights.putAll(grayWeights);
        List<DesiredTarget> targets = new ArrayList<>();
        weights.forEach((target, weight) -> targets.add(new DesiredTarget(target, weight, tagsByAddress.get(target))));
        return new Desired(weights, targets, null);
    }

    /** 组内权重:走既有换算策略,同地址取最大;allEqualWeights 等权判定只在组内(组间互不影响)。 */
    private static Map<String, Integer> groupWeights(SyncPolicy policy, List<Candidate> candidates) {
        if (candidates.isEmpty()) {
            return new LinkedHashMap<>();
        }
        boolean allEqualWeights = candidates.stream()
                .allMatch(candidate -> Double.compare(
                                candidate.instance().weight(),
                                candidates.get(0).instance().weight())
                        == 0);
        Map<String, Integer> weights = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            String address = TargetAddresses.of(candidate.instance().ip(), candidate.port());
            weights.merge(address, kongWeight(policy, candidate.instance().weight(), allEqualWeights), Math::max);
        }
        return weights;
    }

    /**
     * 组间比例(issue 28 受理 ADR:组间比例 → 组内既有策略):base 组保持既有策略权重不变,
     * 灰度组按 weight_percent:(100-weight_percent) 等比缩放;0/100 为边界,非目标组写最小权重 1。
     */
    private static void applyCanaryRatio(
            CanaryPolicy canary, Map<String, Integer> baseWeights, Map<String, Integer> grayWeights) {
        int percent = canary.percent();
        if (percent == CanaryPolicy.MAX_PERCENT) {
            baseWeights.replaceAll((address, weight) -> 1);
            return;
        }
        if (percent == CanaryPolicy.MIN_PERCENT) {
            grayWeights.replaceAll((address, weight) -> 1);
            return;
        }
        double baseSum =
                baseWeights.values().stream().mapToInt(Integer::intValue).sum();
        double graySum =
                grayWeights.values().stream().mapToInt(Integer::intValue).sum();
        double factor = (percent / (100.0 - percent)) * (baseSum / graySum);
        grayWeights.replaceAll((address, weight) -> clampWeight(Math.round(weight * factor)));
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
        return clampWeight(Math.round(value));
    }

    static int clampWeight(long scaled) {
        if (scaled < 1) {
            return 1;
        }
        if (scaled > 65535) {
            return 65535;
        }
        return (int) scaled;
    }
}
