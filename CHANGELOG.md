# 变更记录

本文件记录所有对用户有影响的变更。格式参考 Keep a Changelog，版本号遵循语义化版本。

## [0.9.0] - 2026-12-28

### Added

- 金丝雀发布（issue #28）：`sync_policy.canary` 按实例 metadata 分组灰度——`match.metadata` 单条件（如 `version=v2`）+ `weight_percent`（0–100）定义灰度组占全服流量的百分比；叠加次序为「组间比例 → 组内既有权重策略」（组内先按既有策略归一，整组乘灰度比例）。空灰度组自动全量回落 base（无 503），全灰度组等价全量发布；比例随订阅 PUT 热更新即时生效；不配置 `canary` 时行为与既往完全一致（专项断言）。REST / CLI（`--sync-policy` JSON）/ MCP 三入口透传；灰度调整计入 `nks.targets.changes` 可观测。
- CLI/MCP native 单二进制（issue #32）：GraalVM native-image 产出 `nacos-kong-sync-cli`（linux amd64/arm64 + macos aarch64），CLI 全命令与 `--mcp` stdio 全握手冒烟通过，启动毫秒级；随 Release 附产物与 SHA256。仓内 reachability 元数据（picocli/McpSchema/JSON schema 校验资源/logback status 静音），主服务端不 native 化（范围红线）。

### Compatibility

- 无破坏性变更。`canary` 为 `sync_policy` 新可选块，不配置行为不变（专项断言）；native CLI 与 JVM CLI/MCP 同套测试双模式跑，行为一致；JVM 分发方式不变。

## [0.8.0] - 2026-12-28

### Added

- HTTP remote MCP 端点（issue #31）：主应用暴露 `/mcp`（官方 MCP SDK streamable HTTP transport），与 stdio `--mcp` 并存且**共用同一工具面**（16 个工具逐项一致性测试断言）；鉴权与管理 API 同一道 `X-API-Key`（无/错 key 401）；工具调用走本地管理 REST 同层，`.nks-lock` 语义不受影响。README 双语补 Claude Code / Cursor remote MCP 配置示例——团队共享一个常驻实例，无需每人生成 stdio 启动器。
- 观测增强（issue #47）：新增 `nks.notifications.queue.size` Gauge 与 `nks.notifications.dropped` Counter（告警队列深度与丢弃计数）、`nks.targets.changes` Counter（按 `operation=added|removed|reweighted` 分组）；`nks.reconcile.duration` 启用 P50/P95/P99 分位数（不启用 bucket histogram，控制 series 膨胀）。Grafana dashboard 同步补 4 面板，scrape 测试锁定 Prometheus 渲染名。

### Changed

- CLI 动词注册表化（issue #35）：`ClientModes` 不再硬编码动词表，改为从 picocli 命令树动态派生（`NksCli.topLevelVerbs()`），新增顶层 CLI 命令只改一处注册点；客户端全局选项缺值（如裸 `--server`）在进入 Spring 前拦截，可读错误 + 退出码 2。

### Compatibility

- 无破坏性变更。`/mcp` 默认随主应用可用（受既有 API Key 保护）；新指标为纯新增；CLI/MCP 既有行为回归不变（专项测试断言）。

## [0.7.0] - 2026-12-28

### Added

- 清理失败显式化与恢复路径（issue #34）：`cleanup=true` 清理失败后订阅进入显式 `cleaning_failed` 状态（状态页/CLI/MCP 一致可见），消除"绑定在、同步停"的灰色地带；新增 `POST /api/v1/subscriptions/{name}/resume`，`action=resume_sync` 恢复同步保留绑定（常规订阅幂等空操作）、`action=continue_cleanup` 继续清理直到完成（失败可重试）；`cleaning_failed` 下 update/普通 delete 返回 409 并附 resume 指引；进程重启不静默恢复。CLI `subscription resume`、MCP `subscription_resume`（工具面 15→16）。SQLite V10 迁移新增可空 `state` 列，旧行 NULL 零影响。
- Grafana dashboard 随 Chart 发布（issue #30）：29 面板六组视图（同步循环成功率/时延、Nacos↔Kong 一致性差异、target 变更率、事件量、Kong/注册中心健康、引擎状态），`grafanaDashboard.enabled` values 开关（默认关，开启即渲染带 `grafana_dashboard: "1"` 标注的 ConfigMap，兼容 kube-prometheus-stack sidecar 自动发现）+ 手动导入两条路径；指标名与源码 Micrometer 注册逐一对应。同时补齐 `notifications.*` 全局 values 透出（queueCapacity/timeoutSec/silentWindowSec/webhooks，webhook 支持 existingSecret 引用，token 不进 release history）。
- Web 控制台拓扑视图（issue #33）：订阅详情新增"拓扑视图"标签页，SVG 三层映射（订阅 → Nacos 实例 → Kong upstream/targets），三色状态高亮（在线绿 / 排空黄 / 漂移红），2 秒节流轮询现有 status API，零前端依赖。

### Changed

- README MCP 工具清单修正（issue #42）：11 → 16（补 `subscription_targets_*` 四个与 `subscription_resume`），双语同步。

### Compatibility

- 无破坏性变更。V10 新列可空、既有数据零迁移影响；Chart 新 values（grafanaDashboard/notifications）全部有默认值，不设置时行为不变；控制台仅新增标签页，既有页面不变。

## [0.6.0] - 2026-12-28

### Added

- 告警通知 webhook（issue #29）：六类触发器（`sync_failed` 连续失败 ≥3 次、恢复发 `sync_recovered`、`all_instances_cleared`、`drain_timeout`、`drift_unreconciled`、`engine_stopped` 引擎线程未捕获异常死亡、正常关闭不触发、`kong_unreachable`），出站格式 `generic` 统一 payload + 钉钉/企微/飞书卡片适配器，仅用 JDK HttpClient 不引新依赖；独立 Notifier + 内存有界队列（默认 1024，满丢最旧并计数）单线程消费，失败按 1s/5s/25s 退避重试 3 次，事件按 `(event, subscription[, service])` 在静默窗口（默认 300s，可配）内去重，通知尽力而为绝不反压同步。配置为全局 `nks.notifications.*`/环境变量 + 订阅级 `notifications` 字段（随订阅 PUT 热生效，订阅级优先）；CLI `--notifications` 与 MCP `notifications` 参数随订阅读写。
- 官方 agent skill（issue #40）：新增 `skills/nacos-kong-sync/SKILL.md`（安装/快速上手/日常运维/MCP & CLI/排障五节），`npx skills add wssaidong/nacos-kong-sync` 一键安装给 AI agent，README 加 skills.sh 徽章。

### Compatibility

- 订阅未配置 `notifications` 字段时行为、配置、响应结构完全不变：订阅列表/详情响应不含 `notifications` 键、不配置时回落全局（无全局配置则不投递）、SQLite 新列缺省 `'[]'` 旧行读取为空。

## [0.5.0] - 2026-12-28

### Added

- 多 Kong 集群容灾复制：订阅可添加复制规则向其他 Kong 集群扇出同步（`GET/POST /api/v1/subscriptions/{name}/targets`、`PUT/DELETE .../targets/{cluster}`，CLI/MCP `subscription_targets_*` 透传）；规则可按集群覆盖 sync_policy（如灾站降权），单目标失败独立退避不阻塞其他集群，status 按 cluster 聚合、events 带 cluster 维度，cleanup 遍历所有目标 (#27)
- README 新增界面预览：真实运行截图（控制台订阅列表 / 详情 / 摘流时刻 + CLI），附 compose demo 环境说明 (#36)

### Compatibility

- 无复制规则的订阅行为、配置、API 响应结构完全不变（专项测试断言字节级兼容）；对账引擎零改动，扇出在管理器层完成

## [0.4.0] - 2026-12-28

### Added

- MCP Server（stdio）：`--mcp` 模式暴露 11 个工具（subscription list/get/create/update/delete/status/events/sync、registry list/notify、kong-clusters 只读），delete 带 `cleanup`/`dryRun` 入参；基于官方 MCP Java SDK，日志走 stderr、错误收容不崩进程，README 提供Claude Code 配置示例。(#24)
- CLI：picocli 嵌同 jar + `bin/nks` 包装脚本，命令面与 REST 对等（subscription 8 命令、registry list/notify、cluster list），`--server` / `--api-key`（env `NKS_API_KEY`）指向远端实例，失败非零退出码、各级 `--help` 可用。(#24)

### Changed

- 解绑清理（`cleanup=true`）改为先停同步引擎再清理 Kong，消除清理期间 reconciler 对账重建对象的并发窗口；dry-run 仍零副作用。(#23 评审)

## [0.3.0] - 2026-12-27

### Added


- Helm Chart `charts/nacos-kong-sync`：Deployment（`strategy: Recreate`、强制 `replicaCount=1`）、Service、ServiceAccount、API Key Secret / `existingSecret`、凭据目录 Secret 挂载、SQLite PVC（支持 `existingClaim`、卸载保留）、Ingress、健康探测、Prometheus 指标说明、安全上下文（非 root、只读根文件系统）与完整的 values/README。
- Helm 发布流水线 `.github/workflows/helm-publish.yml`：标签 `v*` 发布到 `oci://ghcr.io/wssaidong/charts`，校验 Chart 版本与 tag 一致；CI 增加 `./scripts/validate-helm.sh` 校验。
- `scripts/validate-helm.sh`：`helm lint --strict` + 多组 values 渲染断言 + 非法配置（缺少 API Key、同时配置两种 API Key、空 `existingSecretKey`、多副本）失败校验。
- README / README.zh-CN 补充 Helm 安装、GHCR OCI 示例与 Chart 文档链接，并补充环境变量 `NKS_MAX_TARGET_EVENTS`。

- 解绑清理：`DELETE /api/subscriptions/{name}?cleanup=true` 支持同步删除该订阅同步到 Kong 的 Upstream/Targets；`dryRun=true` 预览清单；ownership 校验（非本工具创建的跳过并告警）与 Kong Service 引用检查（被引用的默认跳过）。(#22)
- README / README.zh-CN 新增 GHCR 镜像徽章。(#21)

## [0.2.0] - 2026-12-21

### Added

- 订阅级同步策略 `sync_policy`(JSON 配置列)：权重换算策略（缩放/原值/归一化/固定值，gh-18）、实例过滤规则（metadata/cluster include/exclude，gh-17）、target 级 tags 规则（实例 metadata 前缀映射 + 固定标签，gh-11）、优雅摘流 `drain_sec`（gh-14）、upstream 配置收敛 `reconcile_upstream_config`（gh-12）；全部缺省时保持既有行为。
- Kong target 级 tags 下发与解析：仅订阅配置 tags 规则时纳入期望/实际 diff，避免误伤外部标签（gh-11）。
- upstream 配置漂移收敛：可选开启后对 algorithm/hash 系列字段/healthchecks/slots 白名单逐项比对，漂移合并为一次 PATCH，状态暴露 `upstream_drift_at`（gh-12）。
- 优雅摘流：进入 DRAINING 状态先下发 weight=0（配合权重策略可先零权重再删除），实例回归自动取消摘流，超时后 DELETE（gh-14）。
- 实例来源可插拔：注册中心新增 `type`（nacos/http），http 类型走通用 HTTP 实例端点（`{base}/instances?service=` 与 `/services`），跳过 Nacos 探测与凭据校验；新增 `POST /registries/{name}/notify` 通知触发订阅同步（gh-13）。
- Kong Enterprise workspace 支持：集群配置 `workspace`，Admin API 路径自动加 `/{workspace}` 前缀（gh-15）。
- 单副本约束：数据目录 `.nks-lock` 文件锁，第二个实例启动即失败并提示持有者 pid，杜绝多副本同时执行对账（gh-16）。
- target 变更历史：`RecordingKongGateway` 装饰器记录 add/patch/remove 事件（成功才写，失败不影响同步），查询接口 `GET /api/v1/subscriptions/{name}/events` 与行数上限（gh-19）。

## [0.1.0] - 2026-12-19

### Added

- Nacos 1.x / 2.x / 3.x 版本探测与实例列表 HTTP 拉取（v1 / v3 client 接口），支持 HTTP 轮询与 nacos-client gRPC 通知两种通道。
- SQLite 存储与编号 SQL 迁移器（WAL、`schema_migrations`、三张配置表与订阅服务映射表）。
- Kong 3.x Admin API 客户端：upstream 创建、target 分页读取、增/改/删、409/404 冲突恢复、每集群 4 并发、5xx/连接错误重试一次、401/403 停写 60 秒冷却。
- 同步引擎：500ms 合并触发、30 秒定时对账、先加后减、空结果 5 秒复查 + `empty_grace_sec` 宽限（0 / -1 三档）、连续 5 轮写入漂移告警、1/2/4/8/16/30 秒退避、只读计划变更。
- 管理 API：Kong 集群、Nacos 注册中心、订阅 CRUD、状态查询、手动触发同步；统一响应外壳与 400/401/404/409/422/500 错误码；写操作审计日志。
- 订阅归属校验与 `adopt_existing` 接管语义；自动命名与显式 upstream 名校验。
- Micrometer/Prometheus 指标、`/actuator/health`、统一状态快照（七种服务状态）。
- 结构化 JSON 日志（ECS，可通过 `NKS_LOG_FORMAT` 切换），数据目录自动创建与 SQLite 迁移。
- 交付物：多阶段 `Dockerfile`、本地 Nacos/Kong `compose/docker-compose.yml`、`.devcontainer`、`.env.example`、`.editorconfig`、GitHub Actions CI（Maven 门禁 + compose 校验 + 镜像构建）、Dependabot。
- Dev Container 优化：改用 `.devcontainer/Dockerfile`（Ubuntu apt OpenJDK 21，避免 Java feature 依赖 GitHub 下载 SDKMAN），为 DinD 配置 Docker registry mirrors，为 apt/Maven Wrapper/Maven 依赖配置阿里云镜像加速，基础镜像使用 DaoCloud MCR 镜像站；已在 Dev Container 内完成全部真实容器 E2E（23 个场景）验证。
- 完整真实容器 E2E 测试（`-Pit` profile）：真实 PostgreSQL + Kong 3.9.2/3.0.1 + Nacos 2.5.5/3.3.1(鉴权)，覆盖设计第 14 节场景 1–17、两套通道(轮询与 gRPC 推送)、故障隔离恢复、数据面流量与组件重启恢复。
- 文档：`README.md`、`docs/api.md`、`docs/openapi.yaml`、`CONTRIBUTING.md`、`SECURITY.md`、`CHANGELOG.md`。
- Web 控制台：Spring Boot 直接托管原生 HTML/CSS/ES Module 管理界面（Kong 集群、Nacos 注册中心与 VPort、订阅、状态与期望/实际 Targets、手动同步、API Key 解锁/锁定、响应式/移动端布局），静态资源不含密钥且 API 仍由 `X-API-Key` 保护；补充 `ConsoleWebTest` 与 `ApiKeyFilterTest` 覆盖。
- Web 控制台同步观测：新增“同步观测”页面，支持自动刷新、数据一致率与期望/实际 Targets 差异（缺失/多余/权重不一致）、数据滞后/待写检测、状态筛选与 Prometheus 关键指标抓取展示，并在总览、订阅列表与订阅详情中补充一致性徽标/摘要。
- 文档：补充 Mermaid 架构图（`README.md`、`docs/architecture.md`、`docs/higress-nacos-parity.md`），覆盖总体架构、模块依赖、对账流程、时序图、部署拓扑、SQLite ER 图与自动发现流程。

### Added (Higress Nacos parity)

- 通配符订阅 `services: "*"`:参考 Higress Nacos watcher 分页拉取服务列表(1.x/2.x v1 接口与 3.x admin 接口)、过滤 `consumers:` 服务、动态发现/移除服务，Nacos 2.x/3.x 下同时支持推送通道。
- 注册中心 `vport` 虚拟端口:默认端口与按服务/upstream 覆盖，支持 Higress `vport.default` / `vport.services[].{name,value}` 结构。
- 解析 Nacos 实例 metadata，过滤 `register-resource=mcp-bridge` 的 MCP 资源实例，状态新增 `reason=all_filtered`。
- Kong upstream 归属守卫：已存在但缺少本订阅 `nacos-sync:<订阅名>` 标签的 upstream 不会被自动写入/接管。
- 新增 `docs/higress-nacos-parity.md` 与对应真实容器 E2E 测试。

### Changed

- 版本探测严格按设计：只有 200/403 判定为对应版本，其它状态（如 500）返回错误而不是误判。
- 凭据文件名安全校验，阻止路径穿越。
- README、设计状态与实施进度对齐到当前已实现状态。
