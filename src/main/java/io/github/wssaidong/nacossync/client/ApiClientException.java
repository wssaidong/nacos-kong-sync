package io.github.wssaidong.nacossync.client;

/**
 * REST 调用失败;status 为 HTTP 状态码,连接层失败时为 null。
 */
public class ApiClientException extends RuntimeException {

    private final Integer status;

    public ApiClientException(String message) {
        this(message, null, null);
    }

    public ApiClientException(String message, Integer status) {
        this(message, status, null);
    }

    public ApiClientException(String message, Integer status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public Integer status() {
        return status;
    }
}
