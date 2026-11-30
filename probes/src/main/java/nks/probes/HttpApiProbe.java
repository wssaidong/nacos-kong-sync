package nks.probes;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 实测项 4/6:直接调 Nacos 实例列表 HTTP 接口和版本接口。
 *
 * 子命令:
 *   login  --base URL --user U --pass P [--api v1|v3]        登录拿 token(只打印长度)
 *   state  --base URL                                        请求各版本状态/探测接口
 *   list   --base URL --svc S --ns N [--group G] [--api v1|v3client]
 *          [--user U --pass P | --token T] [--header-token] [--healthy-only] [--extra k=v ...]
 *
 * 输出:状态行 + 原始 body(截断),不解析。
 */
public final class HttpApiProbe {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    public static void main(String[] args) throws Exception {
        Map<String, String> a = args(args);
        switch (a.getOrDefault("cmd", "list")) {
            case "login" -> doLogin(a);
            case "state" -> doState(a);
            case "list" -> doList(a);
            default -> throw new IllegalArgumentException("unknown cmd " + a.get("cmd"));
        }
    }

    // ---------- login ----------

    private static void doLogin(Map<String, String> a) throws Exception {
        String base = a.get("base");
        String api = a.getOrDefault("api", "v1");
        String path = api.equals("v3") ? "/nacos/v3/auth/user/login" : "/nacos/v1/auth/users/login";
        long t0 = System.nanoTime();
        HttpResponse<String> r = post(base + path, Map.of(
                "username", a.getOrDefault("user", ""),
                "password", a.getOrDefault("pass", "")));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Out.p("login api=%s status=%d %dms", api, r.statusCode(), ms);
        printBody(r.body(), 400);
        String token = extractToken(r.body());
        Out.p("token %s", token == null ? "NOT FOUND in body" : "len=" + token.length());
    }

    // ---------- state / version probing ----------

    private static void doState(Map<String, String> a) throws Exception {
        String base = trimBase(a.get("base"));
        List<String> paths = List.of(
                "/nacos/v1/ns/instance/list",
                "/nacos/v3/client/ns/instance/list",
                "/nacos/v1/console/server/state",
                "/nacos/v3/console/server/state",
                "/nacos/v3/admin/core/state",
                "/nacos/actuator/health/readiness");
        for (String p : paths) {
            HttpResponse<String> r = get(base + p, Map.of());
            Out.p("GET %s -> %d", p, r.statusCode());
            printBody(r.body(), 200);
        }
    }

    // ---------- instance list ----------

    private static void doList(Map<String, String> a) throws Exception {
        String base = trimBase(a.get("base"));
        String svc = a.getOrDefault("svc", "probe-svc");
        String ns = a.getOrDefault("ns", "public");
        String group = a.getOrDefault("group", "DEFAULT_GROUP");
        String api = a.getOrDefault("api", "v1");
        String path = api.equals("v3client") ? "/nacos/v3/client/ns/instance/list" : "/nacos/v1/ns/instance/list";

        String token = a.containsKey("token") ? a.get("token") : null;
        if (token == null && a.containsKey("user")) {
            HttpResponse<String> lr = post(base + "/nacos/v1/auth/users/login", Map.of(
                    "username", a.get("user"), "password", a.get("pass")));
            if (lr.statusCode() != 200) {
                lr = post(base + "/nacos/v3/auth/user/login", Map.of(
                        "username", a.get("user"), "password", a.get("pass")));
            }
            token = extractToken(lr.body());
            Out.p("auto-login status=%d token=%s", lr.statusCode(),
                    token == null ? "NONE" : "len=" + token.length());
        }

        List<String[]> cases = new ArrayList<>();
        cases.add(new String[]{"plain serviceName, namespaceId=public",
                "serviceName=" + enc(svc) + "&namespaceId=" + enc(ns)});
        cases.add(new String[]{"no namespaceId param",
                "serviceName=" + enc(svc)});
        cases.add(new String[]{"serviceName=group@@svc",
                "serviceName=" + enc(group + "@@" + svc) + "&namespaceId=" + enc(ns)});
        cases.add(new String[]{"serviceName + groupName param",
                "serviceName=" + enc(svc) + "&groupName=" + enc(group) + "&namespaceId=" + enc(ns)});
        if (a.containsKey("healthy-only")) {
            cases.add(new String[]{"healthyOnly=true",
                    "serviceName=" + enc(svc) + "&namespaceId=" + enc(ns) + "&healthyOnly=true"});
        }
        cases.add(new String[]{"nonexistent service",
                "serviceName=" + enc("nks-ghost-" + System.currentTimeMillis()) + "&namespaceId=" + enc(ns)});

        for (String[] c : cases) {
            call(path, base, c[0], c[1], token, a);
        }
    }

    private static void call(String path, String base, String label, String query,
                             String token, Map<String, String> a) throws Exception {
        String q = query;
        if (token != null && !a.containsKey("header-token")) {
            q = query + "&accessToken=" + enc(token);
        }
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(base + path + "?" + q))
                .timeout(Duration.ofSeconds(10)).GET();
        if (token != null && a.containsKey("header-token")) {
            rb.header("accessToken", token);
        }
        long t0 = System.nanoTime();
        HttpResponse<String> r = HTTP.send(rb.build(), HttpResponse.BodyHandlers.ofString());
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Out.p("case=[%s] status=%d %dms len=%d", label, r.statusCode(), ms, r.body().length());
        printBody(r.body(), 600);
    }

    // ---------- http helpers ----------

    private static HttpResponse<String> get(String url, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10)).GET();
        headers.forEach(b::header);
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String url, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .reduce((x, y) -> x + "&" + y).orElse("");
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    }

    // ---------- utils ----------

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String trimBase(String base) {
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private static String extractToken(String body) {
        if (body == null) return null;
        int i = body.indexOf("\"accessToken\":\"");
        if (i < 0) return null;
        int s = i + 15;
        int e = body.indexOf('"', s);
        return e < 0 ? null : body.substring(s, e);
    }

    private static void printBody(String body, int max) {
        if (body == null || body.isEmpty()) {
            Out.raw("  <empty body>");
            return;
        }
        String one = body.replaceAll("\\s+", " ");
        if (one.length() > max) one = one.substring(0, max) + " …<truncated>";
        Out.raw("  body: " + one);
    }

    private static Map<String, String> args(String[] argv) {
        Map<String, String> m = new LinkedHashMap<>();
        if (argv.length > 0 && !argv[0].startsWith("--")) m.put("cmd", argv[0]);
        for (int i = 0; i < argv.length; i++) {
            if (argv[i].startsWith("--")) {
                String k = argv[i].substring(2);
                if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
                    m.put(k, argv[i + 1]);
                } else {
                    m.put(k, "true");
                }
            }
        }
        return m;
    }
}
