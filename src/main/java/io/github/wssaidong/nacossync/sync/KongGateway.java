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

    /**
     * 确保 upstream 存在且归本订阅管理。reconcileConfig 为 true 时按白名单字段与 Kong
     * 实际值对账并 PATCH(issue 12);返回本轮是否检测到配置漂移。
     */
    boolean ensureUpstream(String name, UpstreamConfig config, String subscriptionName, boolean reconcileConfig);

    Map<String, Target> listTargets(String upstream);

    /** tags 非空时随创建/PATCH 一并下发(issue 11);空列表保持既有行为。 */
    void addTarget(String upstream, String target, int weight, List<String> tags);

    void setTargetWeight(String upstream, String targetId, int weight, List<String> tags);

    void removeTarget(String upstream, String targetId);

    Optional<UpstreamInfo> findUpstream(String name);

    void addUpstreamTags(String name, List<String> tags);
}
