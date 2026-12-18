package io.github.wssaidong.nacossync.kong;

/**
 * 访问 Kong Admin API 失败的基类;消息只带操作和状态码,不带凭据。
 */
public class KongException extends RuntimeException {

    public KongException(String message) {
        super(message);
    }

    public KongException(String message, Throwable cause) {
        super(message, cause);
    }
}
