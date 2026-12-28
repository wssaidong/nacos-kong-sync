# 管理 API

所有业务接口（包括 `/actuator/prometheus`）要求请求头 `X-API-Key: <NKS_API_KEY>`；`/actuator/health` 与 Web 控制台静态资源（`/`、`/index.html`、`/favicon.svg`、`/assets/app.js`、`/assets/api.js`、`/assets/ui.js`、`/assets/styles.css`）公开。未配置 `NKS_API_KEY` 时，除健康检查与静态资源外一律 `401`。

浏览器访问 `/` 会打开内置 Web 控制台（详见 README），页面输入 API Key 后所有 `/api/v1/*` 请求都会自动附带 `X-API-Key`。控制台“同步观测”页会基于订阅状态接口计算期望与实际 Targets 的一致性/差异，并携带同一个 API Key 抓取 `/actuator/prometheus` 展示关键指标。

统一返回外壳：

```json
{"success": true, "code": 0, "message": null, "data": {}}
```

列表 `data` 为 `{"items": [...], "total": n}`。字段名使用 snake_case。

## 错误码

| HTTP | 场景 |
| --- | --- |
| 400 | 参数不合法：名称、地址、版本、transport、端口、timeout、`empty_grace_sec`、不可变字段修改、非法 services 写法 |
| 401 | 缺失或错误的 `X-API-Key` |
| 404 | 对象不存在 |
| 409 | 重名；upstream 已被其它订阅占用；upstream 已存在且不是本组件管理（未显式指定 upstream 名 + `adopt_existing=true`）；删除仍被订阅引用的注册中心/Kong 集群 |
| 422 | 连不上 Kong/Nacos、版本不是 Kong 3.x、凭据未配置或验证失败 |
| 500 | 内部错误（响应只返回 `internal error`，不暴露异常类名） |

错误响应示例：

```json
{"success": false, "code": 409, "message": "upstream [x] is already managed by another subscription", "data": null}
```

## Kong 集群

### `POST /api/v1/kong-clusters`

新增时连接一次 Kong Admin API 根路径探测版本；只接受 `3.x`，否则 `422`。

```json
{
  "name": "kong-prod",
  "admin_url": "http://kong-admin.example.com:8001",
  "auth_header": "Kong-Admin-Token",
  "secret_env": "KONG_PROD_ADMIN_TOKEN",
  "readonly": false,
  "timeout_sec": 10,
  "tls_insecure_skip_verify": false
}
```

- `auth_header` 与 `secret_env` 必须同时为空或同时设置；`readonly` 第一批仅做安全停写与状态展示。
- `timeout_sec` / `tls_insecure_skip_verify` 也可放在 `options` 对象里；`options.context_path` 仅注册中心使用。
- 返回：`201` + `KongClusterView`，其中包含探测到的 `version`。

### 其它接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/api/v1/kong-clusters` | 列出 |
| `GET` | `/api/v1/kong-clusters/{name}` | 查询 |
| `PUT` | `/api/v1/kong-clusters/{name}` | 修改（会重新探测版本并重载受影响的订阅） |
| `DELETE` | `/api/v1/kong-clusters/{name}` | 删除；仍被订阅引用返回 `409` |
| `GET` | `/api/v1/kong-clusters/{name}/status` | 连通性、版本、`readonly`、`tls_insecure_skip_verify`、挂载的订阅状态 |

Kong 集群状态示例：

```json
{
  "success": true, "code": 0, "message": null,
  "data": {
    "name": "kong-prod",
    "connected": true,
    "version": "3.9.2",
    "readonly": false,
    "tls_insecure_skip_verify": false,
    "error": null,
    "subscriptions": []
  }
}
```

## Nacos 注册中心

### `POST /api/v1/registries`

```json
{
  "name": "nacos-a",
  "addresses": ["nacos-a1.example.com:8848", "nacos-a2.example.com:8848"],
  "version": "3.x",
  "transport": "auto",
  "poll_interval_sec": 10,
  "username": "nacos",
  "secret_env": "NACOS_A_PASSWORD",
  "options": {"context_path": "/nacos", "timeout_sec": 10, "tls_insecure_skip_verify": false}
}
```

- `version` 留空时自动探测（v3 client 200/403 → `3.x`；否则 v2 200/403 → `2.x`；否则 `1.x`）；新增/修改都会执行一次真实实例查询验凭据。
- `transport`：`auto`（默认，1.x 轮询、2.x/3.x 推送） / `push` / `poll`；1.x 不允许 `push`。
- `username` 与 `secret_env` 必须同时为空或同时设置。
- `vport`（可选，参考 Higress VPort）：`{"default": 8080, "services": [{"name": "demo-svc", "value": 9090}]}`，按服务名或解析出的 upstream 名覆盖实例端口，端口范围 1..65535；详情见 [higress-nacos-parity.md](higress-nacos-parity.md)。
- 返回 `201` + `RegistryView`（包含 `effective_transport` 与 `vport`，不包含任何凭据内容）。

### 其它接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/api/v1/registries` | 列出 |
| `GET` | `/api/v1/registries/{name}` | 查询 |
| `PUT` | `/api/v1/registries/{name}` | 修改（重新探测/验凭据并重载受影响的订阅） |
| `DELETE` | `/api/v1/registries/{name}` | 删除；仍被订阅引用返回 `409` |
| `GET` | `/api/v1/registries/{name}/status` | 连通性、版本、通道、TLS 跳过标记、挂载的订阅状态 |

## 订阅

### `POST /api/v1/subscriptions`

```json
{
  "name": "demo",
  "kong_cluster": "kong-prod",
  "registry": "nacos-a",
  "namespace": "public",
  "group": "DEFAULT_GROUP",
  "services": ["demo-svc", "user-svc"],
  "adopt_existing": false,
  "empty_grace_sec": 300,
  "enabled": true,
  "upstream_config": {
    "algorithm": "round-robin",
    "hash_on": "none",
    "hash_fallback": "none"
  }
}
```

`services` 三种写法：

- 服务名数组：upstream 名自动生成 `nacos.<registry>.<namespace>[.<group>].<service>`。
- 服务名到显式 upstream 名的对象：`{"demo-svc": "my-prefix.demo-svc"}`；也可以写成 Higress 风格的 `{"demo-svc": "demo-svc.DEFAULT_GROUP.public.nacos"}`。显式名字必须符合 Kong 主机名规则，且接管已有外部 upstream 时必须同时设置 `adopt_existing: true`。
- 通配符 `"*"`：参考 Higress Nacos watcher 自动发现当前 namespace + group 下的所有服务，跳过空名和 `consumers:` 前缀服务；服务动态增删，Nacos 2.x/3.x 支持推送通道。订阅返回里 `discover_all=true`、`services=[]`，状态接口列出当前已发现的服务。

规则：

- `name` 只允许小写字母、数字和连字符；`kong_cluster`、`registry`、`namespace` 创建后不能修改。
- 自动生成或显式指定的 upstream 名在同一 Kong 集群内不能与其它订阅冲突（`409`）。
- `empty_grace_sec` 默认 `300`；`0` 表示 5 秒复查后立即摘除；`-1` 表示永不摘除只告警。
- 返回 `201` + `SubscriptionView`，`services` 数组包含每个服务解析出的 `upstream`。

#### 订阅级告警通知（issue 29）

订阅可携带 `notifications` 字段（`POST`/`PUT` 均可整体替换，`PUT` 不携带即保持既有；空数组即清除），随订阅 PUT 热生效：

```json
{
  "notifications": [
    { "url": "https://oapi.dingtalk.com/robot/send?access_token=xxx", "format": "dingtalk" },
    { "url": "https://hook.example/nks", "format": "generic", "events": ["sync_failed", "kong_unreachable"] }
  ]
}
```

- webhook 条目 = `{url, format, events?}`；`format` 取 `dingtalk|wecom|feishu|generic`（缺省 `generic`）；`events` 缺省订阅全部触发器，指定时只发所列事件。
- 未配置订阅级 `notifications` 时回落全局默认 `nks.notifications.webhooks`（见环境变量表）；配置了即完全以订阅级为准（订阅级优先）。
- 触发器六类：`sync_failed`（连续失败 ≥3 次，恢复发 `sync_recovered`）、`all_instances_cleared`、`drain_timeout`、`drift_unreconciled`、`engine_stopped`（引擎线程未捕获异常死亡，正常关闭不触发）、`kong_unreachable`。
- 投递尽力而为、绝不反压同步：内存有界队列（默认 1024，满则丢最旧并计数），单线程消费，失败按 1s/5s/25s 退避重试 3 次，仍失败记日志与计数。
- 节流：事件按 `(event, subscription[, service])` 在静默窗口内去重（默认 300s，可配），窗口内风暴只发首条。
- CLI/MCP：`nks subscription create/update --notifications '<JSON>'`、MCP `subscription_create/update` 的 `notifications` 参数，与 REST 语义一致。

`generic` 格式出站 payload 示例（`occurred_at` 为 RFC-3339，`service` 在无服务维度事件时省略）：

```json
{
  "event": "sync_failed",
  "subscription": "sub-a",
  "cluster": "kong-a",
  "service": "demo-svc",
  "severity": "warning",
  "message": "订阅 [sub-a] 服务 [demo-svc] 在 Kong 集群 [kong-a] 连续 3 次对账失败: connect refused",
  "occurred_at": "2026-12-28T08:00:00Z",
  "data": { "consecutive_failures": 3, "error": "connect refused" }
}
```

三家卡片适配器（同样信息换壳）：钉钉 `{"msgtype":"markdown","markdown":{...}}`、企微 `{"msgtype":"markdown","markdown":{"content":...}}`、飞书 `{"msg_type":"interactive","card":{...}}`（severity 决定卡片颜色：critical 红 / warning 橙 / info 绿）。

### 其它接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/api/v1/subscriptions?kong=&registry=` | 列出，可按 Kong 集群/注册中心过滤 |
| `GET` | `/api/v1/subscriptions/{name}` | 查询 |
| `PUT` | `/api/v1/subscriptions/{name}` | 修改可写字段并重启该订阅同步器 |
| `DELETE` | `/api/v1/subscriptions/{name}` | 删除订阅；默认不动 Kong 上已同步的 upstream/targets；`?cleanup=true` 额外清理，`&dryRun=true` 只返回将删清单不执行 |
| `POST` | `/api/v1/subscriptions/{name}/sync` | 立即触发对账；body 可带 `{"services": ["demo-svc"]}`，留空触发全部 |
| `GET` | `/api/v1/subscriptions/{name}/status` | 每个服务的期望、实际、状态、最近时间与错误 |
| `GET` | `/api/v1/subscriptions/{name}/events` | target 变更历史（add/patch/remove、前后权重、时间）；可按 `service` 过滤，`limit` 默认 100、上限 1000，按时间倒序 |

#### `DELETE /api/v1/subscriptions/{name}?cleanup=true`（解绑清理，issue 22）

默认（不带 `cleanup`）行为不变：只删本地绑定，Kong 上 upstream/targets 保留。带 `cleanup=true` 时按三道防护清理该订阅创建的全部 Upstream 及其 Targets，顺序为先 Targets 后 Upstream：

1. **Ownership 校验**：仅删除符合本工具命名规范（`nacos.<registry>.<namespace>[.<group>].<service>`）的 Upstream；不符合的（如显式命名/人工接管过的）跳过并列入 `warnings`
2. **引用检查**：被 Kong Service 引用（`service.host == upstream 名`）的 Upstream 默认跳过并列入 `skipped`，避免路由悬空 503
3. **Dry-run**：`cleanup=true&dryRun=true` 只返回将删除清单（upstream 与 targets），不执行任何删除

清理成功才删除本地绑定；清理过程中 Kong 访问失败返回 `422`，绑定保留可重试。`dryRun=true` 不带 `cleanup=true` 时按普通删除处理。

清理响应示例（`200`，`data` 为清理报告；默认删除时 `data` 为 `null`）：

```json
{
  "success": true, "code": 0, "message": null,
  "data": {
    "subscription": "demo",
    "dry_run": false,
    "deleted": [
      {"upstream": "nacos.nacos-a.public.demo-svc", "targets": ["10.0.0.1:8001"]}
    ],
    "skipped": [
      {"upstream": "nacos.nacos-a.public.user-svc", "reason": "referenced by Kong service", "referenced_by": ["web-svc"]}
    ],
    "warnings": [
      {"upstream": "existing.upstream", "reason": "not managed by nacos-sync naming convention (nacos.*)"}
    ]
  }
}
```

状态响应示例：

```json
{
  "success": true, "code": 0, "message": null,
  "data": {
    "name": "demo",
    "state": "synced",
    "services": [
      {
        "service": "demo-svc",
        "upstream": "nacos.nacos-a.public.demo-svc",
        "state": "synced",
        "reason": null,
        "desired": [{"target": "10.0.0.1:8001", "weight": 200}],
        "actual": [{"id": "t1", "target": "10.0.0.1:8001", "weight": 200}],
        "last_reconcile_at": "2026-12-19T03:00:00Z",
        "last_success_at": "2026-12-19T03:00:00Z",
        "error": null,
        "pending_writes": 0
      }
    ]
  }
}
```

服务状态取值：`pending`、`synced`、`empty`、`drained`、`error`、`unconfigured`、`disabled`。`reason` 在空状态时给出 `no_instances` / `all_unhealthy` / `all_disabled` / `all_filtered`（全部实例为 `register-resource=mcp-bridge` 的 MCP 资源）；只读集群出现待写变更时 `reason=readonly` 并给出 `pending_writes`。

## 指标与健康检查

- `GET /actuator/health`（公开）：存活/就绪健康状态。
- `GET /actuator/prometheus`（需 `X-API-Key`）：Prometheus 指标，包括 `nks_reconcile_total`、`nks_reconcile_duration_seconds`、`nks_last_success_timestamp`、`nks_subscription_synced`、`nks_targets`、`nks_service_state`、`nks_kong_request_duration_seconds`。

## 审计日志

所有写操作输出一行 `audit` 日志，包含来源 IP（`X-Forwarded-For` 第一个地址或远端地址）、动作、对象名和结果。
