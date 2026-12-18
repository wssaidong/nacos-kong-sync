package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.UpstreamInfo;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 同步器看向 Kong 的唯一入口(设计第 18 节)。单元测试用假实现替换。
 */
public interface KongGateway {

    void ensureUpstream(String name, UpstreamConfig config, String subscriptionName);

    Map<String, Target> listTargets(String upstream);

    void addTarget(String upstream, String target, int weight);

    void setTargetWeight(String upstream, String targetId, int weight);

    void removeTarget(String upstream, String targetId);

    Optional<UpstreamInfo> findUpstream(String name);

    void addUpstreamTags(String name, List<String> tags);
}
