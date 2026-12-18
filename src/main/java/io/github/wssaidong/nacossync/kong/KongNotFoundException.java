package io.github.wssaidong.nacossync.kong;

/**
 * Kong 返回 404:target 或 upstream 不在了。
 */
public class KongNotFoundException extends KongRequestException {

    public KongNotFoundException(String message) {
        super(message);
    }
}
