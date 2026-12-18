package io.github.wssaidong.nacossync.registry;

/**
 * 注册中心配了用户名但读不到凭据。同步器据此把状态标成 unconfigured,不发起连接。
 */
public class NacosCredentialsMissingException extends NacosRequestException {

    public NacosCredentialsMissingException(String message) {
        super(message);
    }
}
