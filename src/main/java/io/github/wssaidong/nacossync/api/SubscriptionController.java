package io.github.wssaidong.nacossync.api;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 订阅管理接口(设计第 7 节)。骨架阶段路径先留着,统一 501。
 */
@RestController
@RequestMapping("/api/v1/subscriptions")
public class SubscriptionController {

    @PostMapping
    public ResponseEntity<ApiResponse<Void>> create() {
        return ApiResponses.notImplemented();
    }

    @GetMapping
    public ResponseEntity<ApiResponse<Void>> list() {
        return ApiResponses.notImplemented();
    }

    @GetMapping("/{name}")
    public ResponseEntity<ApiResponse<Void>> get(@PathVariable String name) {
        return ApiResponses.notImplemented();
    }

    @PutMapping("/{name}")
    public ResponseEntity<ApiResponse<Void>> update(@PathVariable String name) {
        return ApiResponses.notImplemented();
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable String name) {
        return ApiResponses.notImplemented();
    }

    @PostMapping("/{name}/sync")
    public ResponseEntity<ApiResponse<Void>> sync(@PathVariable String name) {
        return ApiResponses.notImplemented();
    }

    @GetMapping("/{name}/status")
    public ResponseEntity<ApiResponse<Void>> status(@PathVariable String name) {
        return ApiResponses.notImplemented();
    }
}
