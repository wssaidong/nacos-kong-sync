package io.github.wssaidong.nacossync.kong;

/**
 * Kong 返回 401/403,或该集群还在 60 秒停写冷却期内。
 */
public class KongAuthException extends KongException {

    public KongAuthException(String message) {
        super(message);
    }
}
