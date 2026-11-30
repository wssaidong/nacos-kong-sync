package io.github.wssaidong.nacossync.domain;

/**
 * 变化通知通道(设计第 6 节)。auto 按版本:2.x、3.x 走 gRPC 推送,1.x 只能轮询。
 */
public enum RegistryTransport {
    AUTO,
    PUSH,
    POLL
}
