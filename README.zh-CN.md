[English](README.md) | [简体中文](README.zh-CN.md)

# nacos-kong-sync

[![GHCR](https://img.shields.io/badge/GHCR-wssaidong%2Fnacos--kong--sync-blue)](https://github.com/wssaidong/nacos-kong-sync/pkgs/container/nacos-kong-sync)

把 Nacos 上的服务实例同步成 Kong 的 Upstream 和 Targets。独立运行、自带管理 API 与 SQLite 存储，一个实例集中管理多个 Kong 集群。

## 功能

- 只写 Upstream 和 Targets，Service、Route 仍由原流程管理。
- Kong：第一批支持 3.x（登记时探测版本，非 3.x 拒绝并返回 422），实例下线用 `DELETE`。
- Nacos：1.x、2.x、3.x 同时接入。2.x/3.x 默认用官方 Java 客户端接收「变了」的信号，实例列表每次用 HTTP 现拉；1.x 只有 HTTP 轮询；也可显式指定 `transport=poll`。
- 参考 Higress Nacos 服务注册能力：支持 `services: "*"` 通配符自动发现（分页服务列表、过滤 `consumers:`、动态增删服务、Nacos 3.x admin 服务列表）、注册中心级 `vport` 虚拟端口（默认 + 按服务/upstream 覆盖）、实例 metadata 过滤（忽略 `register-resource=mcp-bridge` 的 MCP 资源）；详见 [docs/higress-nacos-parity.md](docs/higress-nacos-parity.md)。
- 管理 API：Kong 集群、Nacos 注册中心、订阅的增删改查，状态查询，手动触发对账；`X-API-Key` 鉴权。
- CLI 与 MCP：`bin/nks` 命令行与 `--mcp` stdio 工具面都是管理 API 的薄客户端，语义与 REST 完全一致；`--mcp` 模式只起工具循环，不起 web/reconciler，不读写数据目录与 `.nks-lock`。主应用同时把同一工具面以 remote MCP 端点 `/mcp`（streamable HTTP，`X-API-Key` 保护）暴露给团队共享的 AI 客户端。
- Web 控制台：浏览器打开 `http://<host>:8080/`，输入 `NKS_API_KEY` 即可可视化管理 Kong 集群、Nacos 注册中心（含 VPort）、订阅与目标状态；支持同步观测（数据一致率、期望/实际 Targets 差异、滞后检测、Prometheus 指标、自动刷新）、手动同步、响应式布局，原生静态资源无外部 CDN 依赖；订阅详情内嵌「拓扑视图」（订阅 → Nacos 实例 → Kong targets 三层映射 SVG，三色状态高亮 + 2 秒轮询）。
- 存储：SQLite（WAL）+ 编号 SQL 迁移脚本，配置都在一个文件里，备份即恢复。
- 可靠性：拉不到 Nacos/Kong 时不动 Kong；空结果先 5 秒复查，再按 `empty_grace_sec`（默认 300 秒，0 立即摘，-1 永不摘）摘除；失败按 1/2/4/8/16/30 秒退避；Kong 401/403 停写 60 秒；同一服务连续 5 轮写入记漂移告警。
- 可观测性：统一状态接口 + `/actuator/health` + `/actuator/prometheus` 指标；结构化 JSON 日志（默认 ECS，可切换）。
- 组件挂了不影响流量：Kong 保留最后一刻的 targets。

## 界面预览

以下截图来自真实运行的 demo 环境（compose 起 Nacos 2.5.5 + Kong 3.9.2，两个订阅、多实例多权重、一条摘流记录），搭建步骤见 PR 说明与 [compose/README.md](compose/README.md)。

**Web 控制台**（`http://<host>:8080/`）——订阅与实时同步状态：

[![订阅列表](docs/images/console-subscriptions.png)](docs/images/console-subscriptions.png)

订阅详情抽屉：期望/实际 Targets 明细（含 Kong target id 与权重）：

[![订阅详情](docs/images/console-subscription-detail.png)](docs/images/console-subscription-detail.png)

摘流进行中：`analytics-api` 实例全部从 Nacos 注销，targets 已置零权重等待在途请求排空（`drain_sec` 计时结束后删除）：

[![摘流状态](docs/images/console-subscription-drain.png)](docs/images/console-subscription-drain.png)

订阅详情新增「拓扑视图」tab(纯前端 SVG、零图库依赖):订阅 → Nacos 服务实例 → Kong targets 三层映射,按 status API 字段三色高亮(在线绿 / 摘流黄 / 漂移红),2 秒节流轮询自动刷新:

[![订阅拓扑视图](docs/images/console-topology.png)](docs/images/console-topology.png)

摘流中:实例从 Nacos 下线后,Kong 侧 targets 置零权重等待排空,拓扑以黄色虚线标出:

[![摘流拓扑](docs/images/console-topology-drain.png)](docs/images/console-topology-drain.png)

漂移:只读集群上期望权重与 Kong 实际权重不一致、Kong 侧存在非 Nacos 来源 target,拓扑以红色标出并给出差异明细:

[![漂移拓扑](docs/images/console-topology-drift.png)](docs/images/console-topology-drift.png)

服务无实例 / 空订阅 / Kong 不可达三种边界均有明确展示(另见 `docs/images/console-topology-{noinstances,empty,kongdown}.png`):

[![无实例边界](docs/images/console-topology-noinstances.png)](docs/images/console-topology-noinstances.png)

**CLI（`bin/nks`）**——与 REST 语义完全一致：

[![CLI 输出](docs/images/cli-terminal.png)](docs/images/cli-terminal.png)

## 架构

```mermaid
flowchart LR
  Admin["管理端 / 运维"] -->|"X-API-Key"| Api["管理 API<br/>api/"]
  Cli["运维终端<br/>bin/nks CLI"] -->|"X-API-Key"| Api
  AiCli["AI 客户端<br/>--mcp stdio"] -->|"X-API-Key"| Api
  Browser["浏览器<br/>Web 控制台"] -->|"公开静态资源"| Console["static/<br/>Web 控制台"]
  Browser -->|"X-API-Key /api/v1/*"| Api
  Console -.->|"调用同源 API"| Api
  Prom["Prometheus"] -->|"抓取指标"| Act["Actuator<br/>/actuator/health · /prometheus"]

  subgraph NKS["nacos-kong-sync"]
    Api --> Store["store/<br/>SQLite WAL + 迁移"]
    Api --> Mgr["manager/<br/>SubscriptionManager"]
    Mgr --> Eng["sync/<br/>SyncEngine 对账状态机"]
    Eng --> Reg["registry/<br/>Nacos HTTP 拉取 + gRPC 通知"]
    Eng --> KongClient["kong/<br/>KongAdminClient"]
    Eng --> Metrics["metrics/<br/>Micrometer"]
    Api --> Act
  end

  Store --> DB[("SQLite nks.db")]
  Reg --> Nacos["Nacos 1.x / 2.x / 3.x"]
  KongClient --> Kong["Kong 3.x Admin API"]
  KongClient --> KongData["Kong Proxy / 数据面"]
  KongData --> Backend["业务后端实例"]
  Secret["NKS_SECRET_DIR / 环境变量"] -.-> Reg
  Secret -.-> KongClient
```

完整的总体架构、模块依赖、对账流程、管理面/故障隔离时序、Higress 自动发现流程、部署拓扑与 SQLite ER 图见 [docs/architecture.md](docs/architecture.md)。

## 技术栈

Java 21 · Spring Boot 4.2 · Maven 3.9（Wrapper）· SQLite（spring-jdbc）· Micrometer · JUnit 5 · MockWebServer · Testcontainers 依赖 · Spotless + Checkstyle + JaCoCo

## 快速开始

要求：JDK 21、Maven Wrapper（仓库自带 `./mvnw`）。本地联调 Nacos/Kong 可用 Docker Compose；需要 `.devcontainer` 时用 VS Code / Dev Containers 打开仓库，或执行 `devcontainer up --workspace-folder .`。

```bash
# 构建、测试、格式/静态检查、覆盖率门禁
./mvnw verify

# 启动(默认 :8080;必须先设置 NKS_API_KEY,否则除健康检查外一律 401)
NKS_API_KEY=dev-key NKS_DATA_DIR=./data ./mvnw spring-boot:run
```

Docker：

```bash
docker build -t nacos-kong-sync:local .
docker run --rm -p 8080:8080 \
  -e NKS_API_KEY=dev-key \
  -e NKS_DATA_DIR=/data \
  -v nks-data:/data \
  nacos-kong-sync:local
```

Helm：

```bash
kubectl create secret generic nacos-kong-sync-api-key \
  --from-literal=api-key='replace-with-a-long-random-key'
helm install nacos-kong-sync charts/nacos-kong-sync \
  --set existingSecret=nacos-kong-sync-api-key
```

Chart 必须配置 API Key Secret；`existingSecret`、凭据目录挂载、持久化、Ingress 以及单副本/单 PVC 约束见 [Helm Chart README](charts/nacos-kong-sync/README.md)。打标签发布后，Chart 也会推送到 GHCR：

```bash
helm install nacos-kong-sync oci://ghcr.io/wssaidong/charts/nacos-kong-sync \
  --version 0.2.0 \
  --namespace nacos-kong-sync --create-namespace \
  --set existingSecret=nacos-kong-sync-api-key
```

本地 Nacos 2.5.5 / 3.3.1 与 Kong 3.9.2（DB-backed）+ PostgreSQL：

```bash
docker compose -f compose/docker-compose.yml up -d
# 带上本组件一起起:
docker compose -f compose/docker-compose.yml --profile app up -d --build
```

所有 compose 账号、口令、token 都是本地一次性占位值，不要用于生产。

### 环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `NKS_API_KEY` | 空 | 必填。管理 API 与 `/actuator/prometheus` 的 `X-API-Key` 值；也可放在 `NKS_SECRET_DIR/NKS_API_KEY` 文件 |
| `NKS_LISTEN` | `8080` | 监听端口，支持 `8080` 或 `:8080` |
| `NKS_PORT` | `8080` | `NKS_LISTEN` 未设置时的回退端口配置 |
| `NKS_DATA_DIR` | `./data` | SQLite 文件与 nacos-client 缓存目录 |
| `NKS_SECRET_DIR` | 空 | 凭据目录；Kong/Nacos 配置里只存文件名（`secret_env`），读取顺序为环境变量 → 该目录文件 |
| `NKS_LOG_LEVEL` | `INFO` | 日志级别 |
| `NKS_LOG_FORMAT` | `ecs` | 结构化日志格式：`ecs` / `logstash` / `gelf` |
| `NKS_LIST_TTL_SEC` | `60` | 预留的列表缓存 TTL 配置 |
| `NKS_MAX_TARGET_EVENTS` | `10000` | 单订阅 target 变更事件保留上限 |
| `NKS_NOTIFICATIONS_QUEUE_CAPACITY` | `1024` | 告警 webhook 有界队列容量；满则丢最旧并计数 (issue #29) |
| `NKS_NOTIFICATIONS_TIMEOUT_SEC` | `5` | 单个 webhook 出站投递超时 |
| `NKS_NOTIFICATIONS_SILENT_WINDOW_SEC` | `300` | 静默窗口：按 `(event, subscription[, service])` 去重 |
| `NKS_NOTIFICATIONS_WEBHOOKS_0_URL` / `_0_FORMAT` / `_0_EVENTS_0` | 空 | 全局兜底 webhook 列表（`format`: `dingtalk|wecom|feishu|generic`，缺省 `generic`；`events` 缺省订阅全部触发器） |

### 告警通知 (issue #29)

订阅可携带 `notifications` 字段（订阅级优先于全局兜底；随订阅 PUT 热生效）：

```bash
curl -sS -X PUT http://127.0.0.1:8080/api/v1/subscriptions/demo \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"services":["demo-svc"],"notifications":[{"url":"https://oapi.dingtalk.com/robot/send?access_token=xxx","format":"dingtalk"}]}'
```

触发器：`sync_failed`（连续失败 ≥3 次，恢复发 `sync_recovered`）、`all_instances_cleared`、`drain_timeout`、`drift_unreconciled`、`engine_stopped`、`kong_unreachable`。投递尽力而为、绝不反压同步：内存有界队列（满丢最旧）、单线程消费、失败按 1s/5s/25s 退避重试 3 次、静默窗口内按 `(event, subscription[, service])` 去重。格式：`generic` 统一结构 raw JSON（天然兼容 Alertmanager）+ 钉钉/企微/飞书卡片适配器。payload 结构与示例见 `docs/api.md`。

### 第一次使用

```bash
# 1. 登记 Kong 集群(新增时会连 Admin API 探测版本)
curl -sS -X POST http://127.0.0.1:8080/api/v1/kong-clusters \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"kong-local","admin_url":"http://127.0.0.1:8001"}'

# 2. 登记 Nacos 注册中心(新增时会探测版本并用真实查询验凭据)
curl -sS -X POST http://127.0.0.1:8080/api/v1/registries \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"nacos-local","addresses":["127.0.0.1:8848"],"transport":"poll"}'

# 3. 新增订阅(默认 upstream 名 nacos.<registry>.<namespace>.<service>)
curl -sS -X POST http://127.0.0.1:8080/api/v1/subscriptions \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"demo","kong_cluster":"kong-local","registry":"nacos-local","services":["demo-svc"]}'

# 4. 查看状态
curl -sS -H 'X-API-Key: dev-key' http://127.0.0.1:8080/api/v1/subscriptions/demo/status
```

完整接口、错误码与返回示例见 [docs/api.md](docs/api.md)，OpenAPI 定义见 [docs/openapi.yaml](docs/openapi.yaml)。


## CLI（bin/nks）

`nks` CLI 与 MCP 共用 `client/` 薄客户端模块，只调用管理 API，不在本机读写数据目录；语义与 REST 完全一致。全局选项：`--server`（默认 `http://localhost:8080`）与 `--api-key`（或环境变量 `NKS_API_KEY`）。

```bash
# 前提:服务端已启动并设置好 NKS_API_KEY(客户端与服务端用同一个变量名)
export NKS_API_KEY=dev-key

bin/nks subscription list --kong kong-local --registry nacos-local
bin/nks subscription get demo
bin/nks subscription create --name demo --kong-cluster kong-local --registry nacos-local \
  --services demo-svc --namespace public
bin/nks subscription update demo --services '["a","b"]'   # 仅提交指定字段
bin/nks subscription delete demo --cleanup --dry-run      # 清理预演;去掉 --dry-run 真正执行
bin/nks subscription resume demo --action resume_sync     # 恢复 cleaning_failed 订阅(action 二选一:resume_sync / continue_cleanup)
bin/nks subscription status demo
bin/nks subscription events demo --service demo-svc --limit 20
bin/nks subscription sync demo
bin/nks registry list
bin/nks registry notify nacos-local --services a,b
bin/nks cluster list
```

失败时以非零码退出并在 stderr 输出可读错误；`nks --help`、`nks subscription --help`、`nks subscription create --help` 等各级帮助均可用。`bin/nks` 会在同级 `../target/` 或 `../lib/` 定位主 jar（可用 `NKS_JAR` 显式指定），也可直接 `java -jar nacos-kong-sync.jar subscription list`。

## MCP（--mcp）

`--mcp` 模式把同一套 REST 能力以 MCP tools 暴露给 AI 客户端（stdio transport，基于官方 `io.modelcontextprotocol` Java SDK 实现，与 Spring Boot 4.2 同源的 Jackson 3）。该模式只起 stdio 工具循环：不启动 web/reconciler，不读写数据目录，不触碰 `.nks-lock`，nks 主实例照常独立运行——AI 客户端按会话启停 MCP 进程不影响对账单例。

工具面（16 个，与 CLI 一一对应）：`subscription_list` / `subscription_get` / `subscription_create` / `subscription_update` / `subscription_delete`（`cleanup`、`dryRun` 入参）/ `subscription_resume`（`action` 入参:`resume_sync` 或 `continue_cleanup`,用于 `cleaning_failed` 订阅恢复）/ `subscription_targets_list` / `subscription_targets_add` / `subscription_targets_update` / `subscription_targets_remove`（多集群复制目标）/ `subscription_status` / `subscription_events` / `subscription_sync`、`registry_list` / `registry_notify`、`kong_cluster_list`。上游不可达或鉴权失败时，工具返回可读 error 结果，进程不崩溃、不挂死。

Claude Code 配置示例（`~/.claude.json` 的 `mcpServers` 或项目 `.mcp.json`，复制即用）：

```json
{
  "mcpServers": {
    "nacos-kong-sync": {
      "command": "java",
      "args": [
        "-jar", "/opt/nacos-kong-sync/nacos-kong-sync-0.3.0.jar", "--mcp",
        "--server", "http://127.0.0.1:8080"
      ],
      "env": { "NKS_API_KEY": "replace-with-your-key" }
    }
  }
}
```

### Remote MCP（HTTP）

主应用同时把同一工具面以 remote MCP 服务暴露在 `http://<host>:<port>/mcp`（官方 MCP SDK streamable HTTP transport），团队共享一个常驻实例，无需每个使用者本地配一遍 stdio 启动器。端点与管理 API 共用同一道 `X-API-Key` 鉴权——请求头 `X-API-Key` 携带服务端 `NKS_API_KEY`；不带 key 或 key 错误返回 `401`。两种模式并存互不影响：`--mcp` stdio 行为不变，且两模式注册的工具清单完全一致（16 个，测试断言）。MCP 工具调用走本地管理 REST 同层，`.nks-lock` 语义不受影响。

Claude Code 配置示例（`~/.claude.json` 或项目 `.mcp.json`，复制即用）：

```json
{
  "mcpServers": {
    "nacos-kong-sync": {
      "type": "http",
      "url": "http://127.0.0.1:8080/mcp",
      "headers": { "X-API-Key": "replace-with-your-key" }
    }
  }
}
```

Cursor 配置示例（`~/.cursor/mcp.json`，或 **Settings → MCP → Add MCP server**，类型选 `HTTP`，URL 填 `http://<host>:8080/mcp`，Header 填 `X-API-Key`，值为服务端 API key）：

```json
{
  "mcpServers": {
    "nacos-kong-sync": {
      "url": "http://127.0.0.1:8080/mcp",
      "headers": { "X-API-Key": "replace-with-your-key" }
    }
  }
}
```

## Web 控制台

启动后浏览器访问 `http://<host>:8080/`（端口由 `NKS_LISTEN` / `NKS_PORT` 决定），输入服务端配置的 `NKS_API_KEY` 解锁：

- **总览**：Kong 集群 / 注册中心 / 订阅 / 服务同步指标、需要关注的错误与空结果、订阅状态概览；
- **同步观测**：自动刷新（5/10/30 秒或关闭）、数据一致率、期望与实际 Targets 逐项比对（缺失/多余/权重不一致）、数据滞后检测（超过 `poll_interval_sec × 3` 且至少 30 秒未成功对账）、待写变更统计、一致性筛选（全部/数据不一致/可能滞后/异常与待处理），以及 Prometheus 关键指标摘要（`nks_targets`、`nks_subscription_synced`、`nks_reconcile_total`、`nks_service_state`、`nks_last_success_timestamp`）；支持单服务触发同步与订阅详情抽屉；
- **Kong 集群**：新增/编辑/删除、连通性与版本检测、挂载订阅状态；认证只填 Header 名与凭据环境变量/文件名，不保存真实密钥；
- **Nacos 注册中心**：新增/编辑/删除、版本/传输方式/Context Path/凭据配置、Higress 风格 VPort（默认端口 + 按服务/upstream 覆盖）、连通性与挂载订阅状态；
- **订阅**：新增/编辑/删除、显式服务列表或自定义 upstream 映射、通配符 `*` 自动发现、空宽限、`adopt_existing`、高级 upstream 配置（algorithm/hash/healthchecks）；
- **同步详情**：每个服务的状态、原因、错误、最近成功时间、期望/实际 Targets（含 Kong target id 与权重），支持单服务/全部手动触发同步；
- **安全**：控制台静态页面与 `/assets/*` 公开托管但不含任何密钥；所有 `/api/v1/*` 仍要求 `X-API-Key`。API Key 默认只保存在 `sessionStorage`（当前标签页会话），勾选“记住”后保存在本机 `localStorage`，可随时“锁定控制台”清除；
- **无构建依赖**：页面使用原生 HTML/CSS/ES Module，无外部字体/CDN 依赖，可直接离线或内网使用，并适配桌面与移动端布局。

控制台源码位于 `src/main/resources/static/`（`index.html`、`assets/app.js`、`assets/api.js`、`assets/ui.js`、`assets/styles.css`、`favicon.svg`）。API Key 只会通过请求头 `X-API-Key` 发给本服务，不会写入页面 HTML 或日志。

## Grafana dashboard

应用在 `/actuator/prometheus`（同 `X-API-Key` 保护）暴露 Prometheus 指标。仓库随附的 Grafana dashboard（29 个面板，六组：同步循环 / 一致性 / Target 变更 / 事件量 / 健康度 / 引擎状态）放在 Helm Chart 的 `charts/nacos-kong-sync/files/grafana-dashboard.json`。

**路径 1 —— kube-prometheus-stack sidecar（集群内推荐）**：Chart 可把 dashboard 渲染成带 `grafana_dashboard: "1"` 标注的 ConfigMap；Grafana 开启 `sidecar.dashboards.enabled=true` 且 `sidecar.dashboards.label=grafana_dashboard` 时，sidecar 会自动加载带该标注的 ConfigMap（默认只扫 **Grafana 所在 namespace**，可用 `sidecar.dashboards.searchNamespace` 扩大）。开启方式：

```console
helm upgrade --install nacos-kong-sync charts/nacos-kong-sync \
  --set grafanaDashboard.enabled=true
```

**路径 2 —— 手动导入**：在 Grafana（9+）**Dashboards → New → Import** 导入 `charts/nacos-kong-sync/files/grafana-dashboard.json`，按提示选择抓取本应用的 Prometheus 数据源，并按需选择 `subscription` 模板变量。

**验证**：开启后检查 ConfigMap 与 sidecar 加载：

```console
kubectl get configmap <release>-dashboard -o jsonpath='{.metadata.labels.grafana_dashboard}{"\n"}{.data}{"\n"}' | head
```

然后在 Grafana 的 **Dashboards → Nacos Kong Sync** 找到仪表盘，用 `subscription` 模板变量过滤单个或多个订阅。

以下截图来自真实运行的演示环境（Prometheus 2.53 抓取应用，Grafana 11.4，真实同步循环含实例上下线）：

![同步循环与一致性](docs/images/grafana-sync-loop.jpeg)

![Target 变更与事件量](docs/images/grafana-target-changes.jpeg)

![健康度与引擎状态](docs/images/grafana-engine.jpeg)

## 文档

- 设计开工依据：[docs/design.md](docs/design.md)
- 完整参考版：[docs/design-full-2026-11-30.md](docs/design-full-2026-11-30.md)
- 源码核对事实：[docs/verified-facts.md](docs/verified-facts.md)
- 实测/证据：[docs/evidence/](docs/evidence/)、[probes/](probes/)
- 管理 API：[docs/api.md](docs/api.md)、[docs/openapi.yaml](docs/openapi.yaml)
- Higress Nacos 能力对照：[docs/higress-nacos-parity.md](docs/higress-nacos-parity.md)
- 架构图（Mermaid）：[docs/architecture.md](docs/architecture.md)
- Helm Chart：[charts/nacos-kong-sync/README.md](charts/nacos-kong-sync/README.md)
- 贡献指南：[CONTRIBUTING.md](CONTRIBUTING.md)
- 安全策略：[SECURITY.md](SECURITY.md)
- 变更记录：[CHANGELOG.md](CHANGELOG.md)

## 开发与测试

```bash
./mvnw verify                  # 编译 + 单元/集成测试 + Spotless + Checkstyle + JaCoCo(≥80%)
./mvnw -Pit verify             # 额外跑真实容器完整 E2E(需要 Docker)
./mvnw spotless:apply          # 应用 Palantir Java 格式与导入排序
```

- 单元测试用假实现覆盖对账状态机、空宽限、退避、重试、冲突恢复、凭据缺失、只读等分支。
- 管理 API 测试用 MockWebServer 模拟 Kong/Nacos，覆盖 CRUD、鉴权、错误码、归属冲突与端到端同步链路。
- `-Pit` profile 用 Testcontainers 启动真实 PostgreSQL、Kong 3.9.2 / 3.0.1、Nacos 2.5.5 与 Nacos 3.3.1(开启鉴权),运行 `FullStackE2EIT`、`RestartE2EIT` 与 `HigressFeaturesE2EIT`:覆盖设计第 14 节端到端场景 1–17(多集群/多注册中心隔离、实例注册/注销/权重、冲突与接管、空宽限三档、全不健康与保护阈值、停用/删除保留 Kong 实体、Nacos/Kong 网络故障隔离与恢复、Kong 数据面真实流量、版本矩阵、Nacos 2.x/3.x 轮询与 gRPC 推送通道)、组件重启后从 SQLite 恢复订阅并立即对账,以及 Higress 风格能力(通配符自动发现、VPort 虚拟端口、`mcp-bridge` 资源过滤)。
- `.devcontainer/` 提供 OpenJDK 21（Ubuntu apt）+ Maven Wrapper + Docker-in-Docker + GitHub CLI 开发环境，并默认启用镜像加速：基础镜像使用 `mcr.m.daocloud.io/devcontainers/base:ubuntu-24.04`（可通过 `Dockerfile` 的 `BASE_IMAGE` 覆盖）、apt 使用阿里云 Ubuntu 镜像、Maven Wrapper 与依赖使用阿里云 public 镜像（`MVNW_REPOURL` + `maven-settings.xml`）、DinD 容器内 Docker 配置 DaoCloud/1ms.run registry mirrors，便于在容器内快速拉起 Kong/Nacos/PostgreSQL 跑 E2E。命令行用法：`devcontainer up --workspace-folder .` 启动，`devcontainer exec --workspace-folder . ./mvnw -B -ntp -Pit verify` 在容器内跑完整 E2E。

### 项目结构

```
src/main/java/io/github/wssaidong/nacossync/
  api/        管理 API 控制器、请求/响应模型、校验、API Key 过滤、审计日志、全局异常
  client/     管理 API 薄客户端(api-client,MCP 与 CLI 共用)
  cli/        picocli 命令行(nks,各级 --help)
  mcp/        MCP 工具面(stdio `--mcp` 与主应用 `/mcp` streamable HTTP 端点共用,官方 MCP Java SDK)
  config/     配置属性、数据目录准备、端口与共享 bean
  domain/     KongCluster、Registry、Subscription、ServiceRef、Instance、Target、UpstreamConfig、UpstreamInfo
  store/      SQLite 仓储、编号 SQL 迁移器(SchemaMigrator)
  manager/    SubscriptionManager 生命周期、SyncEngineFactory
  sync/       SyncEngine 对账状态机、InstanceSource/KongGateway 接口、地址归一化
  registry/   Nacos HTTP 实例源、版本探测、凭据解析、nacos-client 通知封装
  kong/       Kong Admin API 客户端(分页/重试/并发/鉴权冷却)
  naming/     upstream 命名与合法性校验
  secrets/    环境变量/凭据目录读取
  net/        出站 HTTP 客户端(TLS 校验策略)
  metrics/    Micrometer 指标
src/main/resources/db/migration/  编号 SQL 迁移脚本
src/main/resources/static/        Web 控制台静态资源(index.html、assets/*、favicon.svg)
bin/nks                           CLI 包装脚本(定位主 jar 后以客户端模式运行)
src/test/java/                     单元测试与 MockWebServer 集成测试
compose/                           本地 Nacos/Kong PostgreSQL 联调环境
charts/nacos-kong-sync/           Helm Chart（Deployment/Service/PVC/Secret/Ingress，OCI 发布）
scripts/                           辅助校验脚本（Helm lint/template 校验）
.devcontainer/                     Dev Container 配置
docs/                              设计、API、证据文档
probes/                            第一阶段实测探针(独立 Maven 模块,不参与生产构建)
```

## 许可

Apache-2.0，见 [LICENSE](LICENSE)。仓库里只放通用代码，不放任何集群地址、账号或内部域名。
