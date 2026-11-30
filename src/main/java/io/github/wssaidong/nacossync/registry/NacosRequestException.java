package io.github.wssaidong.nacossync.registry;

/**
 * 访问 Nacos 失败。消息里只有状态和地址层面的原因,凭据值不进消息(设计第 6 节)。
 */
public class NacosRequestException extends RuntimeException {

    public NacosRequestException(String message) {
        super(message);
    }

    public NacosRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
