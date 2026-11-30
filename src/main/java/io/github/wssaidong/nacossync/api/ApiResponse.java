package io.github.wssaidong.nacossync.api;

/**
 * 统一返回外壳:{"success": true, "code": 0, "message": null, "data": …}
 */
public record ApiResponse<T>(boolean success, int code, String message, T data) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, 0, null, data);
    }

    public static ApiResponse<Void> error(int code, String message) {
        return new ApiResponse<>(false, code, message, null);
    }
}
