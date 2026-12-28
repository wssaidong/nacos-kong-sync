package io.github.wssaidong.nacossync.api;

import io.github.wssaidong.nacossync.api.ApiModels.ReplicationTargetRequest;
import io.github.wssaidong.nacossync.api.ApiModels.ReplicationTargetView;
import io.github.wssaidong.nacossync.api.ApiModels.SubscriptionRequest;
import io.github.wssaidong.nacossync.api.ApiModels.SubscriptionView;
import io.github.wssaidong.nacossync.api.ApiModels.SyncRequest;
import io.github.wssaidong.nacossync.api.ApiModels.TargetEventView;
import io.github.wssaidong.nacossync.api.ApiModels.TriggeredView;
import io.github.wssaidong.nacossync.sync.SubscriptionStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 订阅管理接口(设计第 7 节);targets 子资源为复制规则(issue 27)。
 */
@RestController
@RequestMapping("/api/v1/subscriptions")
public class SubscriptionController {

    private final SubscriptionService service;

    public SubscriptionController(SubscriptionService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<SubscriptionView>> create(@RequestBody SubscriptionRequest request) {
        return ApiResponses.created(service.create(request));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<ApiResponses.ListData<SubscriptionView>>> list(
            @RequestParam(value = "kong", required = false) String kong,
            @RequestParam(value = "registry", required = false) String registry) {
        return ApiResponses.list(service.list(kong, registry));
    }

    @GetMapping("/{name}")
    public ResponseEntity<ApiResponse<SubscriptionView>> get(@PathVariable String name) {
        return ApiResponses.ok(service.get(name));
    }

    @PutMapping("/{name}")
    public ResponseEntity<ApiResponse<SubscriptionView>> update(
            @PathVariable String name, @RequestBody SubscriptionRequest request) {
        return ApiResponses.ok(service.update(name, request));
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<?> delete(
            @PathVariable String name,
            @RequestParam(name = "cleanup", required = false, defaultValue = "false") boolean cleanup,
            @RequestParam(name = "dryRun", required = false, defaultValue = "false") boolean dryRun) {
        ApiModels.SubscriptionCleanupView report = service.deleteWithCleanup(name, cleanup, dryRun);
        if (cleanup) {
            return ApiResponses.ok(report);
        }
        return ApiResponses.empty();
    }

    @PostMapping("/{name}/sync")
    public ResponseEntity<ApiResponse<TriggeredView>> sync(
            @PathVariable String name, @RequestBody(required = false) SyncRequest request) {
        return ApiResponses.ok(service.trigger(name, request));
    }

    @PostMapping("/{name}/resume")
    public ResponseEntity<ApiResponse<ApiModels.ResumeView>> resume(
            @PathVariable String name, @RequestBody(required = false) ApiModels.ResumeRequest request) {
        return ApiResponses.ok(service.resume(name, request));
    }

    @GetMapping("/{name}/status")
    public ResponseEntity<ApiResponse<SubscriptionStatus>> status(@PathVariable String name) {
        return ApiResponses.ok(service.status(name));
    }

    @GetMapping("/{name}/events")
    public ResponseEntity<ApiResponse<ApiResponses.ListData<TargetEventView>>> events(
            @PathVariable String name,
            @RequestParam(value = "service", required = false) String serviceFilter,
            @RequestParam(value = "cluster", required = false) String clusterFilter,
            @RequestParam(value = "limit", required = false) Integer limit) {
        return ApiResponses.list(service.events(name, serviceFilter, clusterFilter, limit));
    }

    @GetMapping("/{name}/targets")
    public ResponseEntity<ApiResponse<ApiResponses.ListData<ReplicationTargetView>>> listTargets(
            @PathVariable String name) {
        return ApiResponses.list(service.listTargets(name));
    }

    @PostMapping("/{name}/targets")
    public ResponseEntity<ApiResponse<ReplicationTargetView>> addTarget(
            @PathVariable String name, @RequestBody ReplicationTargetRequest request) {
        return ApiResponses.created(service.addTarget(name, request));
    }

    @PutMapping("/{name}/targets/{cluster}")
    public ResponseEntity<ApiResponse<ReplicationTargetView>> updateTarget(
            @PathVariable String name, @PathVariable String cluster, @RequestBody ReplicationTargetRequest request) {
        return ApiResponses.ok(service.updateTarget(name, cluster, request));
    }

    @DeleteMapping("/{name}/targets/{cluster}")
    public ResponseEntity<ApiResponse<ReplicationTargetView>> removeTarget(
            @PathVariable String name, @PathVariable String cluster) {
        return ApiResponses.ok(service.removeTarget(name, cluster));
    }
}
