package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.kong.KongNotFoundException;
import java.util.List;
import java.util.Map;

/**
 * 摘流的 Kong 侧执行(issue 14):直接删除,或先零权重等待排空再删。
 */
final class TargetDrain {

    private TargetDrain() {}

    /** 立即 DELETE 全部 target;已被别人删掉的当作完成。 */
    static void removeNow(String upstream, KongGateway gateway, Map<String, Target> actual) {
        for (Target target : actual.values()) {
            try {
                gateway.removeTarget(upstream, target.id());
            } catch (KongNotFoundException ignored) {
                // 别人已经删了,当作完成
            }
        }
    }

    /** 摘流第一阶段:全部 target PATCH weight=0(已是 0 的跳过),等待在途请求排空。 */
    static void zeroWeights(String upstream, KongGateway gateway, Map<String, Target> actual) {
        for (Target target : actual.values()) {
            if (target.weight() == 0) {
                continue;
            }
            try {
                gateway.setTargetWeight(upstream, target.id(), 0, List.of());
                actual.put(target.target(), new Target(target.id(), target.target(), 0, target.tags()));
            } catch (KongNotFoundException gone) {
                actual.remove(target.target());
            }
        }
    }
}
