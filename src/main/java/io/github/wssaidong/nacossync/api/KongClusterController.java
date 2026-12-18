package io.github.wssaidong.nacossync.api;

import io.github.wssaidong.nacossync.api.ApiModels.KongClusterRequest;
import io.github.wssaidong.nacossync.api.ApiModels.KongClusterStatusView;
import io.github.wssaidong.nacossync.api.ApiModels.KongClusterView;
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
 * Kong 集群管理接口(设计第 7 节)。
 */
@RestController
@RequestMapping("/api/v1/kong-clusters")
public class KongClusterController {

    private final KongClusterService service;

    public KongClusterController(KongClusterService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<KongClusterView>> create(@RequestBody KongClusterRequest request) {
        return ApiResponses.created(service.create(request));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<ApiResponses.ListData<KongClusterView>>> list() {
        return ApiResponses.list(service.list());
    }

    @GetMapping("/{name}")
    public ResponseEntity<ApiResponse<KongClusterView>> get(@PathVariable String name) {
        return ApiResponses.ok(service.get(name));
    }

    @PutMapping("/{name}")
    public ResponseEntity<ApiResponse<KongClusterView>> update(
            @PathVariable String name, @RequestBody KongClusterRequest request) {
        return ApiResponses.ok(service.update(name, request));
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable String name) {
        service.delete(name);
        return ApiResponses.empty();
    }

    @GetMapping("/{name}/status")
    public ResponseEntity<ApiResponse<KongClusterStatusView>> status(@PathVariable String name) {
        return ApiResponses.ok(service.status(name));
    }
}
