# 变更记录

本文件记录所有对用户有影响的变更。格式参考 Keep a Changelog，版本号遵循语义化版本。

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
