package io.github.wssaidong.nacossync.domain;

/**
 * 订阅里的一个服务。upstream 为空表示按默认规则生成(设计第 11 节)。
 */
public record ServiceRef(String service, String upstream) {

    public static ServiceRef of(String service) {
        return new ServiceRef(service, null);
    }
}
