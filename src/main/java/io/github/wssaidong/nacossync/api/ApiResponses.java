package io.github.wssaidong.nacossync.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 控制器共用的小工具。骨架阶段所有业务接口统一返回 501 未实现。
 */
final class ApiResponses {

    private static final ResponseEntity<ApiResponse<Void>> NOT_IMPLEMENTED =
            ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED)
                    .body(ApiResponse.error(HttpStatus.NOT_IMPLEMENTED.value(), "not implemented yet"));

    private ApiResponses() {
    }

    static ResponseEntity<ApiResponse<Void>> notImplemented() {
        return NOT_IMPLEMENTED;
    }
}
