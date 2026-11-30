package io.github.wssaidong.nacossync.registry;

import io.github.wssaidong.nacossync.domain.Registry;
import java.util.Map;

/**
 * 版本探测(设计第 9 节,2.5.5 / 3.3.1 实测定稿):
 * v3 client 列表 200 或 403 都是 3.x;404 再试 v2 列表,200 或 403 都是 2.x;再 404 按 1.x 走。
 * 探测不带凭据:3.x 没 token 返回 403 正好是答案。
 */
public final class RegistryVersionDetector {

    private static final String PROBE_SERVICE = "__nks_version_probe__";

    public String detect(Registry registry) {
        NacosHttp http = new NacosHttp(registry);
        int v3 = http.get("/v3/client/ns/instance/list", Map.of("serviceName", PROBE_SERVICE), null)
                .status();
        if (v3 != 404) {
            return "3.x";
        }
        int v2 = http.get("/v2/ns/instance/list", Map.of("serviceName", PROBE_SERVICE), null)
                .status();
        if (v2 != 404) {
            return "2.x";
        }
        return "1.x";
    }
}
