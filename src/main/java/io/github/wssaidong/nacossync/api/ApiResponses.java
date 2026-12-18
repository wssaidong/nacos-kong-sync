package io.github.wssaidong.nacossync.api;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 控制器共用的小工具:统一外壳与列表格式。
 */
final class ApiResponses {

    private ApiResponses() {}

    static <T> ResponseEntity<ApiResponse<T>> ok(T data) {
        return ResponseEntity.ok(ApiResponse.ok(data));
    }

    static <T> ResponseEntity<ApiResponse<T>> created(T data) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(data));
    }

    static <T> ResponseEntity<ApiResponse<ListData<T>>> list(List<T> items) {
        return ResponseEntity.ok(ApiResponse.ok(new ListData<>(items, items.size())));
    }

    static ResponseEntity<ApiResponse<Void>> empty() {
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    record ListData<T>(List<T> items, long total) {}
}
