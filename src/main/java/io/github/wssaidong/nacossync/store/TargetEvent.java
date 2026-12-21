package io.github.wssaidong.nacossync.store;

/**
 * target 变更历史事件(gh-19):一次 add / patch / remove 成功落地后的一条记录。
 */
public record TargetEvent(
        long id,
        String subscription,
        String service,
        String upstream,
        String action,
        String target,
        String targetId,
        Integer weightBefore,
        Integer weightAfter,
        String createdAt) {}
