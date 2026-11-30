package nks.probes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * 实测项 7:Kong target 行为(3.0.1 / 3.9.2 各跑一轮,DB-backed)。
 *
 * 参数:--admin http://localhost:18001 --proxy http://localhost:18008
 *
 * A: upstream+service+route 建好等 3 秒,再写 targets,量「写入->代理生效」延迟(干净路径)。
 * B: 再建第二组 upstream,targets 紧跟着 upstream 写(复现 create 竞态),量生效延迟。
 * C: PATCH 改权重 / 权重 0 摘流量 / 权重恢复。
 * D: DELETE 后同地址重新 POST。
 * E: IPv6 写法与按 id 操作。
 * F: 清理。
 */
public final class KongProbe {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();
    private static final ObjectMapper M = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        Map<String, String> a = Argz.parse(args);
        String admin = trim(a.getOrDefault("admin", "http://localhost:18001"));
        String proxy = trim(a.getOrDefault("proxy", "http://localhost:18008"));
        String alive = "127.0.0.1:8001"; // kong 容器内自己的 admin 端口
        String dead = "127.0.0.1:59999";

        Out.p("admin=%s proxy=%s", admin, proxy);
        Out.p("admin /status -> %d", req("GET", admin, "/status", null).statusCode());

        // ===== A. 干净路径:upstream -> 3s -> targets =====
        String up = "nks-probe-a-" + Long.toHexString(System.currentTimeMillis());
        createRouteStack(admin, up);
        Out.p("sleeping 3s before writing targets (clean path)");
        Thread.sleep(3000);
        long tA0 = System.currentTimeMillis();
        postTarget(admin, up, dead, 1);
        postTarget(admin, up, alive, 1);
        Out.p("targets written %dms after upstream create", System.currentTimeMillis() - tA0);
        int[] imm = burst(proxy + "/nks-probe", 10);
        Out.p("immediately after targets: 10 req -> ok=%d fail=%d", imm[0], imm[1]);
        long[] lat = pollProgress(proxy + "/nks-probe", 20_000);
        Out.p("LATENCY-A targets->traffic: firstSuccess=%sms allOk=%sms (from targets POST)",
                lat[0], lat[1]);

        // ===== B. 竞态路径:targets 紧跟 upstream(0 延时) =====
        String upB = "nks-probe-b-" + Long.toHexString(System.currentTimeMillis());
        createRouteStack(admin, upB);
        postTarget(admin, upB, dead, 1);
        postTarget(admin, upB, alive, 1);
        int[] immB = burst(proxy + "/nks-probe", 10);
        Out.p("[race] immediately after targets: 10 req -> ok=%d fail=%d", immB[0], immB[1]);
        long[] latB = pollProgress(proxy + "/nks-probe", 30_000);
        Out.p("LATENCY-B (race) targets->traffic: firstSuccess=%sms allOk=%sms", latB[0], latB[1]);

        // ===== C. 权重操作(A 组上游上)=====
        String deadId = targetId(admin, up, dead);
        String aliveId = targetId(admin, up, alive);
        Out.p("ids: dead=%s alive=%s", deadId, aliveId);
        listTargets(admin, up, "before weight change");

        HttpResponse<String> pw = patch(admin, "/upstreams/" + up + "/targets/" + deadId, "{\"weight\":0}");
        Out.p("PATCH dead weight=0 -> %d", pw.statusCode());
        print(pw.body());
        long w0 = pollAllOk(proxy + "/nks-probe", 15_000);
        Out.p("LATENCY-C1 weight=0 -> traffic out: %s", w0 < 0 ? "NOT reached in 15s" : w0 + "ms");
        listTargets(admin, up, "after weight=0");

        HttpResponse<String> pw2 = patch(admin, "/upstreams/" + up + "/targets/" + deadId, "{\"weight\":1}");
        Out.p("PATCH dead weight=1 -> %d", pw2.statusCode());
        long w1 = pollPartial(proxy + "/nks-probe", 15_000);
        Out.p("LATENCY-C2 weight=1 -> traffic back: %s", w1 < 0 ? "NOT reached" : w1 + "ms");

        // ===== D. DELETE 后同地址重新 POST =====
        HttpResponse<String> del = req("DELETE", admin, "/upstreams/" + up + "/targets/" + aliveId, null);
        Out.p("DELETE target %s -> %d", alive, del.statusCode());
        HttpResponse<String> gone = req("GET", admin,
                "/upstreams/" + up + "/targets/" + URLEncoder.encode(alive, StandardCharsets.UTF_8), null);
        Out.p("GET deleted target by address -> %d", gone.statusCode());
        HttpResponse<String> re = postJson(admin, "/upstreams/" + up + "/targets",
                "{\"target\":\"%s\",\"weight\":1}".formatted(alive));
        Out.p("re-POST same address -> %d", re.statusCode());
        print(re.body());
        long d = pollAllOk(proxy + "/nks-probe", 15_000);
        Out.p("LATENCY-D re-POST -> traffic: %s", d < 0 ? "NOT reached" : d + "ms");

        // ===== E. IPv6 =====
        HttpResponse<String> v6 = postJson(admin, "/upstreams/" + up + "/targets",
                "{\"target\":\"[::1]:8001\",\"weight\":1}");
        Out.p("POST target [::1]:8001 -> %d", v6.statusCode());
        print(v6.body());
        HttpResponse<String> v6raw = req("GET", admin,
                "/upstreams/" + up + "/targets/" + URLEncoder.encode("[::1]:8001", StandardCharsets.UTF_8), null);
        Out.p("GET target by original string -> %d", v6raw.statusCode());
        String v6Id = targetId(admin, up, "[0000:0000:0000:0000:0000:0000:0000:0001]:8001");
        Out.p("ipv6 target id(normalized)=%s", v6Id);
        if (v6Id != null) {
            Out.p("PATCH ipv6 by id weight=0 -> %d",
                    patch(admin, "/upstreams/" + up + "/targets/" + v6Id, "{\"weight\":0}").statusCode());
            Out.p("DELETE ipv6 by id -> %d",
                    req("DELETE", admin, "/upstreams/" + up + "/targets/" + v6Id, null).statusCode());
        }

        // ===== F. 全摘除后 POST 新活目标量延迟 =====
        patch(admin, "/upstreams/" + up + "/targets/" + targetId(admin, up, dead), "{\"weight\":0}");
        patch(admin, "/upstreams/" + up + "/targets/" + targetId(admin, up, alive), "{\"weight\":0}");
        Thread.sleep(2500);
        int[] af = burst(proxy + "/nks-probe", 10);
        Out.p("all-zero baseline: 10 req -> ok=%d fail=%d", af[0], af[1]);
        long pt0 = System.currentTimeMillis();
        HttpResponse<String> t3 = postJson(admin, "/upstreams/" + up + "/targets",
                "{\"target\":\"[::1]:8001\",\"weight\":1}");
        Out.p("POST new alive target [::1]:8001 -> %d (POST took %dms)",
                t3.statusCode(), System.currentTimeMillis() - pt0);
        long e = pollAllOk(proxy + "/nks-probe", 15_000);
        Out.p("LATENCY-F new-target -> traffic: %s", e < 0 ? "NOT reached in 15s" : e + "ms");

        // ===== G. 清理 =====
        Out.p("DELETE /upstreams/%s -> %d", up, req("DELETE", admin, "/upstreams/" + up, null).statusCode());
        Out.p("DELETE /upstreams/%s -> %d", upB, req("DELETE", admin, "/upstreams/" + upB, null).statusCode());
        Out.p("DELETE /routes -> %d / %d",
                req("DELETE", admin, "/routes/" + up + "-route", null).statusCode(),
                req("DELETE", admin, "/routes/" + upB + "-route", null).statusCode());
        Out.p("DELETE /services -> %d / %d",
                req("DELETE", admin, "/services/" + up + "-svc", null).statusCode(),
                req("DELETE", admin, "/services/" + upB + "-svc", null).statusCode());
        Out.p("verify upstreams gone -> %d / %d",
                req("GET", admin, "/upstreams/" + up, null).statusCode(),
                req("GET", admin, "/upstreams/" + upB, null).statusCode());
    }

    private static void createRouteStack(String admin, String up) throws Exception {
        HttpResponse<String> ur = postJson(admin, "/upstreams", "{\"name\":\"%s\"}".formatted(up));
        Out.p("POST /upstreams %s -> %d", up, ur.statusCode());
        if (ur.statusCode() >= 300) { print(ur.body()); throw new IllegalStateException("upstream create failed"); }
        Out.p("POST /services -> %d", postJson(admin, "/services",
                "{\"name\":\"%s\",\"host\":\"%s\",\"port\":80,\"protocol\":\"http\"}".formatted(up + "-svc", up)).statusCode());
        Out.p("POST /routes -> %d", postJson(admin, "/services/" + up + "-svc/routes",
                "{\"name\":\"%s\",\"paths\":[\"/nks-probe\"],\"strip_path\":true}".formatted(up + "-route")).statusCode());
    }

    private static void postTarget(String admin, String up, String target, int weight) throws Exception {
        HttpResponse<String> r = postJson(admin, "/upstreams/" + up + "/targets",
                "{\"target\":\"%s\",\"weight\":%d}".formatted(target, weight));
        Out.p("POST target %s -> %d", target, r.statusCode());
        if (r.statusCode() >= 300) print(r.body());
    }

    private static void listTargets(String admin, String up, String when) throws Exception {
        JsonNode n = M.readTree(req("GET", admin, "/upstreams/" + up + "/targets?size=100", null).body());
        StringBuilder sb = new StringBuilder();
        for (JsonNode t : n.get("data")) {
            sb.append(t.get("target").asText()).append("(w").append(t.get("weight").asInt()).append(") ");
        }
        Out.p("targets [%s]: %s", when, sb);
    }

    private static String targetId(String admin, String up, String targetOrPrefix) throws Exception {
        JsonNode n = M.readTree(req("GET", admin, "/upstreams/" + up + "/targets?size=100", null).body());
        for (JsonNode t : n.get("data")) {
            String s = t.get("target").asText();
            if (s.equals(targetOrPrefix) || s.startsWith(targetOrPrefix)) {
                return t.get("id").asText();
            }
        }
        return null;
    }

    private static long[] pollProgress(String url, long timeoutMs) {
        long first = -1, allOk = -1;
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < timeoutMs) {
            int ok = burst(url, 10)[0];
            if (ok > 0 && first < 0) first = System.currentTimeMillis() - start;
            if (ok == 10) { allOk = System.currentTimeMillis() - start; break; }
            sleep(100);
        }
        return new long[]{first, allOk};
    }

    private static long pollAllOk(String url, long timeoutMs) {
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (burst(url, 10)[0] == 10) return System.currentTimeMillis() - start;
            sleep(100);
        }
        return -1;
    }

    private static long pollPartial(String url, long timeoutMs) {
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (burst(url, 10)[0] >= 3) return System.currentTimeMillis() - start;
            sleep(100);
        }
        return -1;
    }

    private static int[] burst(String url, int n) {
        int ok = 0, fail = 0;
        for (int i = 0; i < n; i++) {
            try {
                HttpResponse<String> r = HTTP.send(
                        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) ok++; else fail++;
            } catch (Exception e) {
                fail++;
            }
        }
        return new int[]{ok, fail};
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static HttpResponse<String> postJson(String base, String path, String json) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> patch(String base, String path, String json) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> req(String method, String base, String path, String json) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10));
        if (json != null) {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void print(String body) {
        if (body == null || body.isEmpty()) return;
        String one = body.replaceAll("\\s+", " ");
        Out.raw("  body: " + (one.length() > 300 ? one.substring(0, 300) + " …<truncated>" : one));
    }

    private static String trim(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
