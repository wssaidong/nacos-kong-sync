package io.github.wssaidong.nacossync.api;

import io.github.wssaidong.nacossync.api.ApiModels.RegistryRequest;
import io.github.wssaidong.nacossync.api.ApiModels.RegistryStatusView;
import io.github.wssaidong.nacossync.api.ApiModels.RegistryView;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 注册中心管理接口(设计第 7 节)。
 */
@RestController
@RequestMapping("/api/v1/registries")
public class RegistryController {

    private final RegistryService service;

    public RegistryController(RegistryService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<RegistryView>> create(@RequestBody RegistryRequest request) {
        return ApiResponses.created(service.create(request));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<ApiResponses.ListData<RegistryView>>> list() {
        return ApiResponses.list(service.list());
    }

    @GetMapping("/{name}")
    public ResponseEntity<ApiResponse<RegistryView>> get(@PathVariable String name) {
        return ApiResponses.ok(service.get(name));
    }

    @PutMapping("/{name}")
    public ResponseEntity<ApiResponse<RegistryView>> update(
            @PathVariable String name, @RequestBody RegistryRequest request) {
        return ApiResponses.ok(service.update(name, request));
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable String name) {
        service.delete(name);
        return ApiResponses.empty();
    }

    @GetMapping("/{name}/status")
    public ResponseEntity<ApiResponse<RegistryStatusView>> status(@PathVariable String name) {
        return ApiResponses.ok(service.status(name));
    }

    /** 实例变更 webhook(issue 13):通知组件按服务维度触发全量对账。 */
    @PostMapping("/{name}/notify")
    public ResponseEntity<ApiResponse<ApiModels.TriggeredView>> notify(
            @PathVariable String name, @RequestBody(required = false) ApiModels.RegistryNotifyRequest request) {
        return ApiResponses.ok(service.notify(name, request));
    }
}
