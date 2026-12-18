package io.github.wssaidong.nacossync.kong;

/**
 * 配置了 auth_header/secret_env 但凭据读不到。同步器把状态标成 unconfigured。
 */
public class KongCredentialsMissingException extends KongException {

    public KongCredentialsMissingException(String message) {
        super(message);
    }
}
