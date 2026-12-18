package io.github.wssaidong.nacossync.kong;

/**
 * Kong 返回了非预期状态码或网络失败。
 */
public class KongRequestException extends KongException {

    public KongRequestException(String message) {
        super(message);
    }

    public KongRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
