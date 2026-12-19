# 架构图（Mermaid）

本文档用 Mermaid 补充系统的总体架构、模块依赖、对账流程、关键时序、部署拓扑、SQLite 数据模型与 Higress 风格自动发现流程。图中内容与当前实现一致（含 Web 控制台、`services: "*"` 自动发现、VPort、`register-resource=mcp-bridge` 过滤、推送/轮询双通道）。

## 1. 系统上下文与总体架构

```mermaid
flowchart LR
  Admin["运维 / 管理端<br/>curl · CI"]
  Browser["浏览器<br/>Web 控制台"]
  Prom["Prometheus"]

  subgraph NKS["nacos-kong-sync（单进程，Java 21 + Spring Boot 4）"]
    direction TB
    Api["api/<br/>REST 控制器 · X-API-Key 过滤 · 参数校验<br/>统一响应/错误码 · 审计日志"]
    Console["static/<br/>Web 控制台（index.html · assets/*）<br/>原生 HTML/CSS/ES Module · 公开静态资源"]
    Manager["manager/<br/>SubscriptionManager<br/>启动错峰 · 配置变更只重载受影响订阅"]
    Engine["sync/<br/>SyncEngine（一条订阅一个）<br/>对账状态机 · 空宽限/退避/漂移/只读<br/>通配符服务发现 · 指标上报"]
    Store["store/<br/>Repository · SchemaMigrator<br/>WAL · 编号 SQL 迁移"]
    Registry["registry/<br/>NacosInstanceSource（HTTP 现拉）<br/>NacosNotifier（gRPC 通知，仅当信号）<br/>版本探测 · 凭据解析 · 服务列表"]
    Kong["kong/<br/>KongAdminClient<br/>分页 · 4 并发 · 5xx/连接重试<br/>401/403 冷却 60s · upstream 归属守卫"]
    Metrics["metrics/<br/>SyncMetrics（Micrometer）"]
    Logs["audit / ECS JSON 日志<br/>标准输出"]
  end

  Sqlite[("SQLite 文件<br/>data/nks.db（WAL）")]
  Nacos["Nacos 集群<br/>1.x / 2.x / 3.x"]
  KongCluster["Kong 集群（3.x，可多套）<br/>Admin API + Proxy"]
  Backend["业务后端实例"]

  Admin -->|"HTTP :8080 /api/v1/*"| Api
  Browser -->|"GET / · /assets/*"| Console
  Browser -->|"X-API-Key /api/v1/*"| Api
  Console -.->|"调用同源 API"| Api
  Prom -->|"GET /actuator/prometheus"| Api
  Api --> Store
  Api --> Engine
  Api --> Manager
  Store --> Sqlite
  Manager --> Engine
  Engine --> Registry
  Engine --> Kong
  Engine --> Metrics
  Api --> Logs
  Registry -->|"HTTP 现拉实例 / 服务列表"| Nacos
  Nacos -.->|"gRPC 推送: 某服务变了"| Registry
  Kong -->|"Admin API 写 upstream/target"| KongCluster
  Browser -.->|"业务请求"| KongCluster
  KongCluster --> Backend
  Prom -->|"抓取指标"| Metrics
```

## 2. 模块与依赖关系

```mermaid
flowchart TB
  api["api/<br/>Controller · Service · DTO · Filter · Audit"]
  manager["manager/<br/>SubscriptionManager · SyncEngineFactory"]
  sync["sync/<br/>SyncEngine · InstanceSource · KongGateway<br/>TargetAddresses · DiscoveryFilters · 状态模型"]
  registry["registry/<br/>NacosInstanceSource · NacosNotifier<br/>NacosHttp · NacosInstanceParser<br/>NacosServiceListParser · RegistryVersionDetector"]
  kong["kong/<br/>KongAdminClient · 异常体系"]
  store["store/<br/>KongCluster/Registry/SubscriptionRepository<br/>SchemaMigrator"]
  naming["naming/<br/>UpstreamNaming · ServiceUpstreams"]
  domain["domain/<br/>KongCluster · Registry · Subscription<br/>ServiceRef · Vport · Instance · Target · UpstreamConfig"]
  config["config/<br/>NksProperties · AppBeansConfig<br/>DataSourceDirConfig · ServerPortConfig · DataDirInitializer"]
  secrets["secrets/<br/>SecretLookup（环境变量 → 凭据目录）"]
  net["net/<br/>HttpClients（超时/TLS 校验策略）"]
  metrics["metrics/<br/>SyncMetrics"]
  json["json/<br/>JsonCodec（统一 Jackson 3 Mapper）"]

  api --> manager
  api --> store
  api --> registry
  api --> kong
  api --> naming
  api --> sync
  api --> domain
  manager --> store
  manager --> sync
  manager --> registry
  manager --> kong
  manager --> naming
  manager --> metrics
  sync --> registry
  sync --> kong
  sync --> naming
  sync --> metrics
  sync --> domain
  registry --> net
  registry --> secrets
  registry --> domain
  registry --> json
  kong --> net
  kong --> secrets
  kong --> domain
  kong --> json
  store --> domain
  store --> json
  naming --> domain
  config --> secrets
  config --> registry
  api --> secrets
```

## 3. 一次对账流程（单订阅单服务）

```mermaid
flowchart TD
  Trigger["触发: Nacos 推送 / 轮询周期 / 30s 定时对账 / POST sync / 配置变更 / 启动"] --> Merge["同一服务 500ms 合并触发<br/>同一服务同时只跑一轮"]
  Merge --> Cred{"凭据可读？"}
  Cred -->|否| Unconfigured["state=unconfigured<br/>不连接 Nacos/Kong，30s 后再试"]
  Cred -->|是| Pull["NacosInstanceSource.listInstances<br/>每次 HTTP 现拉（不使用 SDK 缓存）"]
  Pull --> Filter["过滤期望实例<br/>healthy=true · enabled=true · weight>0<br/>跳过 register-resource=mcp-bridge<br/>应用 vport 端口覆盖<br/>权重 ×100 四舍五入，范围 1..65535"]
  Filter --> IsEmpty{"期望为空？"}
  IsEmpty -->|否| Ensure["KongAdminClient.ensureUpstream<br/>校验/创建 upstream 与 nacos-sync 标签"]
  Ensure --> ListActual["GET /upstreams/{u}/targets 分页读全"]
  ListActual --> Diff["比较期望与实际<br/>先加后减: POST 新增 → PATCH 改权重 → DELETE 下线"]
  Diff --> Synced["state=synced<br/>更新期望/实际/时间戳/指标"]
  Synced --> Drift{"连续 5 轮写 Kong？"}
  Drift -->|是| DriftWarn["记录漂移告警（只告警不改行为）"]
  Drift -->|否| Done["结束本轮"]
  IsEmpty -->|是| ListActualEmpty["GET 当前 targets"]
  ListActualEmpty --> NoTargets{"Kong 上没有 target？"}
  NoTargets -->|是| EmptyOnly["state=empty<br/>reason=no_instances/all_unhealthy/all_disabled/all_filtered"]
  NoTargets -->|否| Recheck["5 秒后复查仍为空？"]
  Recheck -->|否| Cancel["取消空计时，恢复正常对账"]
  Recheck -->|是| Grace{"empty_grace_sec"}
  Grace -->|300 默认| Wait["连续空满宽限期<br/>期间实例恢复则取消摘除"]
  Grace -->|0| Drain["DELETE 全部 target<br/>state=drained"]
  Grace -->|-1| Keep["永不摘除，只告警<br/>state=empty"]
  Wait --> Drain
  Synced --> Done
  DriftWarn --> Done
```

## 4. 管理 API 创建订阅与首次对账时序

```mermaid
sequenceDiagram
  autonumber
  actor Ops as 管理端
  participant API as 管理 API
  participant DB as SQLite
  participant Mgr as SubscriptionManager
  participant Eng as SyncEngine
  participant Nacos as Nacos
  participant Kong as Kong Admin API

  Ops->>API: POST /api/v1/subscriptions<br/>X-API-Key
  API->>API: 校验 name/services/namespace/group<br/>解析 upstream 命名与 VPort 配置
  API->>DB: 检查引用、重名、upstream 冲突
  alt 显式服务订阅且 upstream 已存在
    API->>Kong: GET /upstreams/{name} 检查标签归属
    alt 外部 upstream 且未 adopt_existing
      Kong-->>API: 404 / 外部分类标签
      API-->>Ops: 409 Conflict
    else 可接管或新建
      API->>Kong: PATCH /upstreams/{name} 合并 nacos-sync 标签（接管时）
      Kong-->>API: 200
    end
  end
  API->>DB: INSERT subscriptions + subscription_services
  API->>Mgr: reload(name)
  Mgr->>Eng: create + start(initialDelay)
  API-->>Ops: 201 + SubscriptionView（含解析后的 upstream）
  Eng->>Eng: 500ms 合并触发
  Eng->>Nacos: GET 实例列表（1.x/2.x v1；3.x v3 client）
  Nacos-->>Eng: 原始实例列表
  Eng->>Eng: 过滤 + 权重换算 + VPort + metadata 过滤
  Eng->>Kong: ensureUpstream（创建时写 nacos-sync / nacos-sync:<sub> 标签）
  Kong-->>Eng: upstream 信息
  Eng->>Kong: GET /upstreams/{u}/targets?size=1000 分页
  Kong-->>Eng: 当前 targets
  Eng->>Kong: 先 POST/PATCH，再按 id DELETE
  Kong-->>Eng: 2xx
  Eng->>Eng: 更新状态快照 + Metrics + last_success 时间戳
```

## 5. Nacos 变化通知与故障隔离时序

```mermaid
sequenceDiagram
  autonumber
  participant Nacos as Nacos 2.x / 3.x
  participant Notifier as NacosNotifier<br/>（gRPC 客户端）
  participant Eng as SyncEngine
  participant Kong as Kong Admin API
  participant DB as 状态/指标

  Nacos-->>Notifier: 实例变化事件（只当信号）
  Notifier-->>Eng: 回调只把服务名入队并捕获异常
  Eng->>Eng: 500ms 合并触发
  Eng->>Nacos: HTTP 现拉该服务实例列表
  alt Nacos 不可达或返回异常
    Eng->>DB: 该服务 state=error，按 1/2/4/8/16/30s 退避
    Note over Eng,Kong: 不写 Kong，Kong 保留最后一刻 targets<br/>同订阅其它服务/其它订阅不受影响
  else Nacos 正常
    Eng->>Kong: 读 targets 并执行差异写入
    alt Kong 返回 401/403
      Eng->>DB: 该 service 置 error，该集群停写 60s 冷却
    else Kong 正常
      Eng->>DB: state=synced / empty / drained
    end
  end
```

## 6. Higress 风格通配符自动发现流程

```mermaid
flowchart LR
  Tick["发现周期到<br/>poll_interval_sec"] --> List["分页拉取 Nacos 服务列表<br/>1.x/2.x: /nacos/v1/ns/service/list<br/>3.x: /nacos/v3/admin/ns/service/list（鉴权）"]
  List --> Filter["Higress shouldSubscribe 过滤<br/>跳过空名与 consumers:* 前缀"]
  Filter --> IsNew{"新发现服务？"}
  IsNew -->|是| Derive["UpstreamNaming.derive()<br/>创建 ServiceRuntime 与 upstream 映射"]
  Derive --> Channel{"effective_transport"}
  Channel -->|push| Watch["NacosNotifier.watch(service)"]
  Channel -->|poll| Poll["按 poll 周期触发"]
  Watch --> Sync["触发 SyncEngine 对账"]
  Poll --> Sync
  IsNew -->|否| Existing["保留现有 runtime 并继续对账"]
  Filter --> Gone{"已发现但本次不在列表？"}
  Gone -->|是| Retire["标记 retired 并触发空结果对账<br/>5s 复查 + empty_grace_sec"]
  Retire --> Unwatch["drained 后 unwatch 并移除 runtime<br/>Kong upstream 保留、targets 已摘空"]
  Gone -->|否| Idle["等待下一轮发现"]
  Existing --> Idle
```

## 7. 部署拓扑（单副本）

```mermaid
flowchart LR
  subgraph Build["构建与交付"]
    Devcontainer[".devcontainer<br/>Java 21 + Maven + Docker-in-Docker"]
    Dockerfile["Dockerfile<br/>多阶段构建 · 非 root · /data 卷"]
    CI["GitHub Actions CI<br/>mvn verify · compose 校验 · 镜像构建 · -Pit 真实容器 E2E"]
  end

  subgraph Runtime["生产运行（单副本）"]
    App["nacos-kong-sync 容器<br/>:8080（NKS_LISTEN）<br/>NKS_API_KEY 鉴权"]
    DataVol[("持久化数据卷<br/>SQLite nks.db + nacos-client 缓存")]
    Secret[("密钥管理 / NKS_SECRET_DIR<br/>Kong token · Nacos 密码文件")]
    PromServer["Prometheus"]
    AdminNet["受控管理网络 / 跳板机<br/>浏览器 Web 控制台"]
  end

  subgraph Backends["外部依赖"]
    KongA["Kong 集群甲<br/>Admin API :8001 · Proxy :8000"]
    KongB["Kong 集群乙<br/>Admin API :8001 · Proxy :8000"]
    NacosA["Nacos A（3.x）"]
    NacosB["Nacos B（2.x/1.x）"]
    Apps["业务后端实例"]
  end

  Devcontainer -.-> App
  Dockerfile --> App
  CI -.-> Dockerfile
  App --> DataVol
  App --> Secret
  AdminNet -->|"公开静态页面 + X-API-Key :8080/api/v1/*"| App
  PromServer -->|"抓取 /actuator/prometheus"| App
  App -->|"HTTP 拉取 / gRPC 订阅"| NacosA
  App -->|"HTTP 拉取 / gRPC 订阅"| NacosB
  App -->|"Admin API"| KongA
  App -->|"Admin API"| KongB
  KongA --> Apps
  KongB --> Apps
```

## 8. SQLite 数据模型（ER）

```mermaid
erDiagram
  KONG_CLUSTERS {
    TEXT name PK
    TEXT admin_url
    TEXT auth_header
    TEXT secret_env
    INTEGER readonly
    TEXT options
    TEXT version
    TEXT created_at
    TEXT updated_at
  }
  REGISTRIES {
    TEXT name PK
    TEXT addresses
    TEXT version
    TEXT transport
    INTEGER poll_interval_sec
    TEXT username
    TEXT secret_env
    TEXT options
    TEXT created_at
    TEXT updated_at
  }
  SUBSCRIPTIONS {
    TEXT name PK
    TEXT kong_cluster
    TEXT registry
    TEXT namespace
    TEXT group_name
    TEXT services
    INTEGER adopt_existing
    TEXT upstream_config
    INTEGER empty_grace_sec
    INTEGER enabled
    INTEGER discover_all
    TEXT created_at
    TEXT updated_at
  }
  SUBSCRIPTION_SERVICES {
    TEXT subscription PK
    TEXT service PK
    TEXT kong_cluster
    TEXT upstream
  }
  SCHEMA_MIGRATIONS {
    INTEGER version PK
    TEXT filename
    TEXT applied_at
  }
  KONG_CLUSTERS ||--o{ SUBSCRIPTIONS : kong_cluster
  REGISTRIES ||--o{ SUBSCRIPTIONS : registry
  SUBSCRIPTIONS ||--o{ SUBSCRIPTION_SERVICES : subscription
  KONG_CLUSTERS ||--o{ SUBSCRIPTION_SERVICES : kong_cluster
```

说明：`options` 保存超时/TLS/context_path/VPort 等 JSON；`services` 保存显式服务列表（`discover_all=1` 时为空）；`subscription_services` 对 `(kong_cluster, upstream)` 建唯一索引，数据库不保存任何凭据内容。
