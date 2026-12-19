# Nacos → Kong 服务同步组件:全面设计方案(Java)

2026-11-30 · 语言按你的选择用 Java · 取代此前所有版本(Go 版 r2、一页纸版)

只想看结论读第 1 节。要评审实现读第 8 节(同步引擎)、第 9 节(Nacos 接入)、第 10 节(Kong 写入规则)。要直接开工读第 15 节(实施计划)。

## 1. 摘要

**做什么**:一个独立运行的服务 `nacos-kong-sync`。你在这里登记 Nacos 注册中心、Kong 集群和订阅;它盯着订阅的服务,把可用实例写成 Kong 的 Upstream 和 Targets。Service 和 Route 仍然由原来的流程管理。

**已定的选择**(你之前在 Item 3 上选的,本版照办)

| 要定的事 | 选择 |
| --- | --- |
| 形态 | 独立服务,通过 Kong Admin API 写入。不做 Kong 插件,不依赖任何现有服务 |
| 同步范围 | 只写 Upstream 和 Targets。不建 Service、Route,不往 Nacos 写任何东西 |
| 配置管理 | 组件自带管理 API(带 API Key),配置存在 SQLite |
| 部署关系 | 一个组件集中管多个 Kong 集群;每个 Kong 集群可以订阅多个 Nacos |
| Nacos 版本 | 1.x、2.x、3.x 同时接入。2.x、3.x 用 gRPC 推送,1.x 用 HTTP 轮询 |
| 拉实例 | 每次对账用 HTTP 现拉,不走 SDK 缓存 |
| 语言 | Java 21 + Spring Boot 4 + Maven |
| 仓库 | GitHub 新公开仓库 `wssaidong/nacos-kong-sync`,Apache-2.0,只放通用代码 |
| 第一批范围 | 单副本;按服务名精确订阅 |
| Kong 版本 | 第一批只支持 Kong 3.x(owner 2026-11-30 定)。实例下线用 `DELETE`;2.x 放第二批 |

**还剩一件要你定**:服务一个可用实例都不剩时,Kong 上的 target 怎么处理。本版做成订阅上的一个参数 `empty_grace_sec`,默认 300(等 5 分钟再摘),三种取值都在下面第 8 节写清。你在 Item 3 上点一个即可,不影响别的设计。

**一次同步**(单位是订阅里的一个服务,对应 Kong 上的一个 upstream)

1. Nacos 推送「某服务变了」。1.x 没有推送,由定时器触发。
2. 等 500ms,把这期间同一个服务的多次变化合成一次。
3. 现拉这个服务的可用实例(期望),再拉 Kong 上对应 upstream 的当前 targets(实际)。
4. 有差异才写 Kong:新地址 POST;权重变了用 PATCH;实例下线用 DELETE 把这个地址的记录删掉。
5. 此外每 30 秒把所有服务对账一遍。推送丢了,下一次对账会补上。

**名词**

| 词 | 意义 |
| --- | --- |
| 注册中心 | 一个 Nacos 集群 |
| Kong 集群 | 一套 Kong 的 Admin API 入口 |
| 订阅 | 一条同步规则:把某个注册中心里某些服务的实例,同步到某个 Kong 集群 |
| 期望 | Nacos 上某个服务当前可以上线的实例:`healthy` 为 true、权重大于 0(列表接口不返回 `enabled=false` 的实例,不用再按 `enabled` 过滤,见第 9 节) |
| 实际 | Kong 上某个 upstream 当前在线的 target |
| 对账 | 比较期望和实际,把实际改成期望 |
| 同步器 | 负责一条订阅的后台任务 |

## 2. 背景与目标

**背景**:线上有多个 Nacos(1.x、2.x、3.x 并存),服务注册在 Nacos 上,流量入口是 Kong。现在 upstream 和 target 要手工维护,扩容下线靠人改,容易漏。

**目标**:

1. 订阅关系可以在组件里增删改,不用改代码。
2. Nacos 上实例上线、下线、权重变化、健康状态变化,Kong 上的 targets 跟着变,延迟在秒级(1.x 在一个轮询周期内,默认 10 秒)。
3. 一个组件管多个 Kong 集群,每个 Kong 集群可以订阅多个 Nacos。
4. 出错只影响出错的那一个服务,不影响别的服务,也不影响已有流量。
5. 组件自身崩溃或被重启时,Kong 保留最后一刻的 targets,流量不断。

**非目标**(第一批明确不做,候选见第 17 节):

- 不建 Service、Route,不写 Nacos,不碰 Kong 的其它实体。
- 不做管理界面、不做 YAML 导入导出。
- 不做多副本、不做通配符订阅、不做一份订阅写多个 Kong 集群。
- 不合并多个 Nacos 里同名服务的实例。
- 不做「实例全部不健康也保留 target」的额外保护:保留与否看 Nacos 服务有没有设保护阈值,组件只按接口返回的 `healthy` 算(理由见第 8 节「保护阈值」)。
- 不支持 Kong 2.x:第一批只支持 3.x(理由见第 10 节)。

## 3. 需求

**功能需求**

| 编号 | 需求 | 验收口径 |
| --- | --- | --- |
| F1 | 登记、修改、删除 Kong 集群 | 新增时连一次 Admin API 并记下版本;不是 3.x 拒绝登记 |
| F2 | 登记、修改、删除 Nacos 注册中心 | 新增时探测版本,并用一次真实查询验凭据 |
| F3 | 新增、修改、停用、删除订阅 | 订阅里可列多个服务,每个服务可指定 upstream 名 |
| F4 | 实例变化同步到 Kong | 管理面 1 秒内看到变化;下线 1 秒内摘除(1.x 在轮询周期内)。数据面接流量的延迟另算:阶段一实测 0.1–3.6 秒 |
| F5 | 权重同步 | Nacos 权重 × 100 写入 Kong target |
| F6 | 自动命名 | 默认 `nacos.<注册中心>.<namespace>[.<group>].<服务名>` |
| F7 | 接管已有 upstream | 必须显式声明 `adopt_existing` |
| F8 | 状态查询 | 每个服务的期望、实际、状态、最近一次对账时间和错误 |
| F9 | 手动触发对账 | `POST /api/v1/subscriptions/{name}/sync` |
| F10 | 指标和健康检查 | `/actuator/health`、`/actuator/prometheus` |

**非功能需求**

| 编号 | 需求 | 口径 |
| --- | --- | --- |
| N1 | 不误删 | 拉不到 Nacos 或 Kong 时不动 Kong。空结果要复查再摘 |
| N2 | 隔离 | 一个服务出错不挡别的服务;一个注册中心或 Kong 集群出问题只影响挂在它上面的订阅 |
| N3 | 可观测 | 每个服务有状态;每条订阅有最近一次成功对账时间,能直接告警 |
| N4 | 凭据不落库 | 数据库只存凭据的名字;接口返回里永远不出现凭据内容 |
| N5 | 可重复 | 同一份配置重启后行为一致;对账是幂等的 |
| N6 | 质量门禁 | 单元测试覆盖率不低于 80%,`mvn verify` 通过,每个 PR 由另一个 worker 独立审查 |

## 4. 总体架构

```
你 ──管理 API(带 API Key)──► nacos-kong-sync ──► SQLite(注册中心、Kong 集群、订阅)

nacos-kong-sync 内部(Spring Boot)
  api/         管理 API:校验 API Key 和参数,读写 SQLite,通知订阅管理器
  manager/     订阅管理器:读出库里的订阅,启停对应的同步器。配置变了只动受影响的订阅
  sync/        同步器:一条订阅一个。收到变化信号或到了对账时间,按服务做一轮对账
  registry/    Nacos 客户端:两种 —— gRPC 通知(2.x、3.x)和 HTTP 拉实例(所有版本)
  kong/        Kong 客户端:Admin API 封装
  store/       SQLite 读写和表结构迁移
  naming/      upstream 命名和归一化
  metrics/     指标

对外
  Nacos 2.x / 3.x ──gRPC 推送「某服务变了」──► nacos-client(NamingService)
  同步器 ──HTTP 拉实例──► Nacos 1.x / 2.x / 3.x
  同步器 ──Admin API:建 upstream,新增 target,改 target 权重──► Kong 集群甲、乙、…
```

| 部分 | 职责 | 关键约束 |
| --- | --- | --- |
| 管理 API | 校验 API Key 和参数,读写 SQLite,通知订阅管理器 | 所有写操作记审计日志 |
| 订阅管理器 | 读出库里的订阅,启停对应的同步器 | 配置变更只重启受影响的那条订阅 |
| 同步器 | 一条订阅一个。收到信号或到时间就按服务做一轮:拉期望、拉实际、比较、写 Kong | 同一个服务同一时间只跑一轮 |
| Nacos 客户端 | 通知(SDK)+ 拉实例(HTTP,自己写) | 不用 SDK 缓存 |
| Kong 客户端 | 查、建、改 upstream;查 target;新增、改、删 target | 几个调用,自己封装 |
| 存储 | SQLite,三类配置各一张表 | WAL 模式 |

**部署视图**:一个进程 + 一个数据卷(放 SQLite 文件和 SDK 缓存目录)。第一批单副本。

> 实现后的 Mermaid 架构图(总体架构、模块依赖、对账流程、管理面/故障隔离时序、Higress 自动发现流程、部署拓扑、SQLite ER 图)见 [architecture.md](architecture.md)。

## 5. 技术选型

| 用途 | 选择 | 说明 |
| --- | --- | --- |
| 语言 | Java 21(LTS) | 本机有 Corretto 21.0.6。Spring Boot 4 要求 17+,Java 21 有虚拟线程,拉 Nacos 和 Kong 都是阻塞 IO,适合 |
| 框架 | Spring Boot 4.2.0 | Web 层用 `spring-boot-starter-web`;Actuator 提供 health 和 Prometheus 指标 |
| 构建 | Maven 3.9 + Maven Wrapper | `mvn verify` 一条命令跑完测试和门禁 |
| Nacos 变化通知 | `com.alibaba.nacos:nacos-client`(只用 `NamingService` 订阅) | 只当「变了」的信号。实例不走它 |
| Nacos 实例列表 | 自己用 `RestClient` 写 HTTP 调用 | 按注册中心版本走两条路,见第 9 节 |
| Kong | 自己用 `RestClient` 封装 Admin API | 一共几个调用,不值得引 SDK |
| JSON | Jackson(Spring Boot 自带) | |
| 存储 | `org.xerial:sqlite-jdbc` + `spring-jdbc`(`JdbcTemplate`) | 纯 Java,不用 CGO。WAL 模式。表结构用编号 SQL 脚本自建迁移器(见下) |
| 调度 | Spring `TaskScheduler` + 虚拟线程 | 对账是阻塞 IO,虚拟线程合适 |
| 指标 | Micrometer + Actuator `/actuator/prometheus` | |
| 日志 | SLF4J + Logback,JSON 输出到标准输出 | nacos-client 的日志会打进我们的 Logback,见第 9 节 |
| 测试 | JUnit 5、Spring Boot Test、Testcontainers(Nacos/Kong)、MockWebServer(WireMock)、JaCoCo | 单元测试用假实现,集成测试用真容器 |
| 交付 | 可执行 jar + `eclipse-temurin:21-jre` 镜像 | |

**为什么不用现成的表结构迁移工具**:Flyway 和 Liquibase 都不官方支持 SQLite。为一个 SQLite 文件引一套迁移框架不划算。迁移器自己写,不到 150 行:按版本号顺序执行 `db/migration/V1__init.sql` 这类脚本,每个脚本一个事务,执行过的版本记在 `schema_migrations` 表。

**没选的**:

| 方案 | 为什么不选 |
| --- | --- |
| Nacos 官方 Java SDK 查实例 | 它的查询读的是订阅缓存,不是实时列表。要「每次现拉」只能自己发 HTTP |
| Kong 官方 Java SDK | 要的调用只有几个,自己封装更好控制错误语义(409/404 的处理) |
| Postgres | 第一批单副本,SQLite 够用。备份就是拷一个文件 |
| gRPC 全量实现(Nacos 侧) | 通知只当信号,HTTP 现拉更简单也更准。多一个 gRPC 依赖不值得 |

## 6. 领域模型与存储

三类配置。接口里用名字引用,名字创建后不能改。所有名字只允许小写字母、数字和连字符 `-`。

| 表 | 字段 | 说明 |
| --- | --- | --- |
| `kong_clusters` | `name` `admin_url` `auth_header` `secret_env` `options` `version` `readonly` | `auth_header` 和 `secret_env`:调 Admin API 时带哪个请求头,值从哪里读。两个都留空表示不鉴权。`options` 里是 `timeout_sec`、`tls_insecure_skip_verify`。`version` 是新增时探测到的 Kong 版本。第一批只接受 3.x。`readonly` 是这个集群的只读开关,默认 false,只读模式排第三阶段(附录 B);骨架 `V1__init.sql` 已按专列建 |
| `registries` | `name` `addresses` `version` `transport` `poll_interval_sec` `username` `secret_env` `options` | `addresses` 是 `host:port` 列表,填主端口(默认 8848)。`version` 填 `1.x`、`2.x` 或 `3.x`,留空就自动探测。`transport` 是 `auto`、`push` 或 `poll`:2.x、3.x 默认用 gRPC 通知,1.x 只能轮询。`poll_interval_sec` 只对轮询生效,默认 10。`options` 里是 `context_path`(默认 `/nacos`)、`timeout_sec`、`tls_insecure_skip_verify` |
| `subscriptions` | 见下表 | 一条订阅只读一个注册中心,只写一个 Kong 集群 |

订阅的字段:

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `kong_cluster`、`registry` | 必填 | 创建后不能改,要换就删了重建 |
| `namespace`、`group` | `public`、`DEFAULT_GROUP` | `namespace` 填 namespace ID。创建后不能改 |
| `services` | 必填 | 两种写法,见第 11 节。可以增减服务。改某个服务的 upstream 名,等于删掉它再加一个 |
| `adopt_existing` | `false` | 要不要接管已有的 upstream,见第 10 节 |
| `upstream_config` | 空 | 本组件新建 upstream 时的配置:`algorithm`、`hash_on` 系列、`healthchecks`,按白名单字段透传。空就是轮询,不带健康检查 |
| `empty_grace_sec` | `300`(待你定) | 服务一个可用实例都不剩时怎么办。`0`:5 秒后复查仍为空,就摘除全部 target。大于 0:连续空这么多秒才摘。`-1`:一直保留,只告警 |
| `enabled` | `true` | |

两项不做开关:Kong 权重 = Nacos 权重 × 100,四舍五入,最小 1,最大 65535;定时对账固定 30 秒。

另外有一张 `subscription_services` 表,记每个服务解析出的 upstream 名。`kong_cluster` 加 `upstream` 唯一,保证一个 Kong 集群里一个 upstream 只归一条订阅里的一个服务。

**存储规则**:

- 凭据不进数据库。库里只存凭据的名字,每轮对账开始时才去读。读取顺序:先找同名环境变量,再找凭据目录(环境变量 `NKS_SECRET_DIR`)下的同名文件。读不到就把订阅标成 `unconfigured`,不发起连接。
- 删除注册中心或 Kong 集群时,还有订阅在用它,返回 409。
- 运行状态(每个服务的期望、实际、最近一次对账结果)只在内存里。重启后第一轮对账就会重建。
- 配置都在 SQLite 的一个文件里,备份这个文件就能恢复。

## 7. 管理 API

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| POST、GET | `/api/v1/kong-clusters` | 新增、列出 Kong 集群。新增和修改时连一次 Admin API,记下版本;不是 3.x 返回 422 |
| GET、PUT、DELETE | `/api/v1/kong-clusters/{name}` | 查、改、删 |
| GET | `/api/v1/kong-clusters/{name}/status` | 连通性、Kong 版本、挂在它上面的订阅状态 |
| POST、GET | `/api/v1/registries` | 新增、列出注册中心。新增和修改时连一次:探测版本,用一次真实查询验凭据 |
| GET、PUT、DELETE | `/api/v1/registries/{name}` | 查、改、删 |
| GET | `/api/v1/registries/{name}/status` | 连通性、版本、用的通道、挂在它上面的订阅状态 |
| POST、GET | `/api/v1/subscriptions` | 新增、列出订阅。列表支持 `?kong=`、`?registry=` 过滤 |
| GET、PUT、DELETE | `/api/v1/subscriptions/{name}` | 查、改、删。返回里带每个服务解析出的 upstream 名 |
| POST | `/api/v1/subscriptions/{name}/sync` | 立即对账一次 |
| GET | `/api/v1/subscriptions/{name}/status` | 每个服务的状态、期望、实际、最近一次对账的时间和错误 |
| GET | `/actuator/health`、`/actuator/prometheus` | 健康、指标 |

- 返回统一是 `{"success": true, "code": 0, "message": null, "data": …}`。列表的 `data` 是 `{"items": […], "total": n}`。
- 参数不合法返回 400。重名、upstream 归属冲突返回 409。引用的对象不存在返回 404。连不上 Kong 或 Nacos、凭据没配置或不对返回 422,并写明原因。

例子:接一个 Nacos 到一个 Kong 集群,订阅两个服务。

```
POST /api/v1/kong-clusters
{"name": "kong-prod", "admin_url": "http://kong-admin.example.com:8001",
 "auth_header": "Kong-Admin-Token", "secret_env": "KONG_PROD_ADMIN_TOKEN"}

POST /api/v1/registries
{"name": "nacos-a", "addresses": ["nacos-a1.example.com:8848", "nacos-a2.example.com:8848"],
 "username": "nacos", "secret_env": "NACOS_A_PASSWORD"}

POST /api/v1/subscriptions
{"name": "demo", "kong_cluster": "kong-prod", "registry": "nacos-a",
 "services": ["demo-svc", "user-svc"]}
```

新增后不用再做任何事。服务有实例注册上来,`kong-prod` 上就会出现 `nacos.nacos-a.public.demo-svc` 和 `nacos.nacos-a.public.user-svc` 两个 upstream,targets 跟着实例变。

## 8. 同步引擎

**启动和生命周期**

- 进程启动时读出所有启用的订阅,逐个启动同步器。相邻两个错开一点时间,总共不超过 10 秒,避免同时压到 Nacos 和 Kong。启动后立即对账一轮。
- 订阅、它用的注册中心、它用的 Kong 集群,任何一个改了,只重启这一条订阅的同步器。
- 停用或删除订阅:停掉同步器。Kong 上的 upstream 和 targets 原样保留。
- 一条订阅一个同步器。同一个服务同一时间只跑一轮,写的顺序有保证。

**一轮对账**(订阅里的一个服务,对应 Kong 上的一个 upstream)

1. 触发,三种来源之一:Nacos 推送(带服务名)、到了对账时间、有人调了 `POST /sync`。触发只是把服务名放进待处理集合。
2. 合并:等 500ms。这期间同一个服务的多次触发只做一轮。
3. 读凭据。读不到就把订阅标成 `unconfigured`,这一轮结束。
4. 拉期望:一次 HTTP 请求。只留 `healthy` 为 true 且权重大于 0 的实例(`enabled=false` 的实例列表接口根本不返回),权重按第 6 节的规则换算。
5. 拉实际:upstream 不存在、期望又不是空,就先新建(规则见第 10 节);期望是空就不建。然后 `GET /upstreams/{u}/targets`,分页拉全,得到「地址 → 权重」。本组件不写权重 0,离线的地址直接删记录。
6. 比较,先加后减:
   - 期望里有、实际里没有:POST 这个地址,带权重。
   - 两边都有、权重不一样:PATCH 这个地址的权重。实际里的权重是 0(别人手工设的)也算不一样。
   - 实际里有、期望里没有:DELETE 这个地址的记录。
   - 两边一样:不写。
7. 第 4 步或第 5 步任何一次失败:这个服务这一轮不写 Kong,状态记为 `error`,按 1 秒、2 秒、4 秒退避重试,最长 30 秒一次。同一订阅里别的服务不受影响。

**从「有」变成「空」**

期望为空,而 Kong 上这个 upstream 还有 target:

- 5 秒后再拉一次。还是空,才开始计时。
- 计时满 `empty_grace_sec` 才摘:到期之后,在一轮拉到空的对账里,把全部 target 的记录删除。值是 0 就复查后马上摘,是 -1 就不摘。
- 等待期间拉到非空,计时作废。拉失败按失败处理,不动 Kong,计时不变。
- Kong 上本来就没有 target(比如名字写错,或者服务还没部署):没有东西可摘,只把状态记为 `empty`。

**保护阈值**(Nacos 自己的规则,别当保证用)

- 每个服务在 Nacos 上有一个保护阈值(`protectThreshold`)。健康实例的占比不大于它时,Nacos 把所有实例都标成「健康」返回。
- **但阈值只对显式建过的服务生效**:实例注册时隐式建出来的服务没有这项配置,阈值不起作用,实例全部不健康时接口照实返回 `healthy=false`。
- 所以不能假设「实例全部不健康,target 不会被摘」。真实行为分两种:
  - 显式建过、设了阈值的服务:接口返回「全部健康」,target 不摘。
  - 没设阈值的服务:期望变空,走下面的复查 + `empty_grace_sec`,到期摘除,状态 `drained`。
- 3.x 的 v3 client 接口没有 `reachProtectionThreshold` 参数(源码核对);`healthyOnly` 也不用,过滤全在组件这边做。
- 状态的 `reason` 要写清空的原因:`no_instances`(一个实例都没有)、`all_unhealthy`(实例在但都不健康)、`all_disabled`(权重不大于 0)。三种原因进宽限期时都告警,不能等 300 秒后才发现要摘空。
- 想「全不健康也保留 target」,放第二批加一个显式开关。

**1.x 的订阅**

没有推送。每个服务按 `poll_interval_sec` 查一次,这一轮就是它的对账,不再另跑定时对账。

**保护规则**

| 规则 | 原因 |
| --- | --- |
| 拉不到 Nacos 或 Kong 时,不动 Kong | 拉不到不等于没有实例。宁可晚,不可错 |
| 空结果要复查,还要等 `empty_grace_sec` 才摘 | 防止一次异常的空结果把流量全摘掉,也防止 Nacos 重启的故障传到 Kong |
| 推送只当触发器,实例每次现拉,不读 SDK 里的缓存 | 推送丢了、通道断了、有人手工改过 Kong,都会在下一次对账改正 |
| SDK 的回调只把服务名放进待处理集合,不做别的,并且自己 catch 住异常 | 回调跑在 SDK 自己的线程里,抛出去会打断 SDK 的事件分发 |
| 先加后减 | 换实例的瞬间不至于没有可用的 target |
| 一个 upstream 在一个 Kong 集群里只归一条订阅 | 两条订阅同时写一个 upstream 会互相覆盖 |
| 同一个服务连续 5 轮对账都写了 Kong | 通常是有别的工具或人在写同一个 upstream,或者 Nacos 实例列表在抖。记一条漂移并告警,只告警,不改行为 |
| 订阅里去掉一个服务时,要真的退订 | Java 客户端支持退订(见第 9 节);退订后这个服务不再有推送。一个(注册中心, namespace)上的服务全部去掉时,才关掉这个客户端 |
| 客户端要收到空列表的推送 | 默认 `namingPushEmptyProtection=false`,空列表也会发事件(见第 9 节),正好是我们要的信号。不要改成 true |
| 客户端的缓存目录指到数据目录 | 容器里 `${user.home}/nacos/...` 可能不可写 |

**并发模型**(Java 落地要点)

- 每个(注册中心, namespace)一个 `NamingService`,也就是一条 gRPC 连接。它有自己的若干线程:鉴权刷新、重订(redo)、后台更新任务、gRPC 事件循环、磁盘缓存刷新。**一个客户端不是零成本**,实例数多时要评估线程数。
- 对账任务跑在虚拟线程上,按(订阅, 服务)为单位,同一个服务同一时间只跑一轮。
- SDK 的事件回调线程只做一件事:把服务名塞进一个并发队列(用 `ConcurrentLinkedQueue` 或 `LinkedBlockingQueue`)。所有真正的 IO 都在对账线程里做。

## 9. Nacos 多版本接入

**版本矩阵**

| 注册中心版本 | 变化通知 | 拉实例 | 鉴权登录 |
| --- | --- | --- | --- |
| 1.x | 无,用 HTTP 轮询 | `/nacos/v1/ns/instance/list` | `/nacos/v1/auth/users/login` |
| 2.x | gRPC(nacos-client) | `/nacos/v1/ns/instance/list` | `/nacos/v1/auth/users/login` |
| 3.x | gRPC(nacos-client) | `/nacos/v3/client/ns/instance/list` | `/nacos/v1/auth/users/login`(3.x 也支持 `/v3/auth/user/login`) |

**实例怎么拉**

| 注册中心版本 | 接口 | 返回 |
| --- | --- | --- |
| 1.x、2.x | `GET <context_path>/v1/ns/instance/list?namespaceId=…&serviceName=…` | `{"hosts": [{"ip": …, "port": …, "weight": …, "healthy": …, "enabled": …}], …}` |
| 3.x | `GET <context_path>/v3/client/ns/instance/list?namespaceId=…&groupName=…&serviceName=…` | `{"code": 0, "message": "success", "data": [ …实例… ]}` |

- 为什么分两条路:v1、v2 的命名接口在 Nacos 3.0 和 3.1 还在,3.2.0 起从源码里删掉了。v3 client 的这条接口从 3.0.0 起每个 3.x 版本都有。
- 三个版本都按主端口(默认 8848)加 `context_path` 请求。**已实测:3.x 的 v3 client 接口就在主端口上**(无 token 返回 403,不是 404)。
- `serviceName` 的写法:1.x、2.x 传 `分组名@@服务名`;3.x 传纯服务名,分组放在 `groupName`。**2.5.5 已实测**:传 `serviceName=demo&groupName=DEFAULT_GROUP` 可用,返回里的 `name` 是 `DEFAULT_GROUP@@demo` 形式;1.x 未测。
- 三个版本的列表接口都不返回 `enabled=false` 的实例(1.4.8、2.5.5、3.3.1 源码核对,2.5.5 / 3.3.1 实测),所以 `enabled` 实际不用过滤,保留判断只为防御。
- 标签选择器(LabelSelector)不认:组件按服务名拉这个服务的全部实例,不看服务上配的标签选择器(源码推断,未实测)。
- 不传 `udpPort`。1.x 和 2.x 上传了,组件会被登记成 UDP 订阅者。
- 不依赖 `healthyOnly`,过滤在组件这边做;v3 client 接口也没有对应的 `reachProtectionThreshold` 参数(源码核对)。原因见第 8 节「保护阈值」。
- 鉴权:开了鉴权,先 `POST <context_path>/v1/auth/users/login`,表单参数 `username`、`password`,返回里的 `accessToken` 就是 token。之后每个请求带请求头 `accessToken`。鉴权失败是 HTTP 403,收到 403 就重新登录一次再试。token 只放内存,不落盘。
- `addresses` 有多个时,一个连不上换下一个。

**2026-11-30 实测(真实容器 2.5.5 与 3.3.1,原始记录见 `docs/evidence/nacos-versions-2.5.5-vs-3.3.1.md`)**

| 路径 | 2.5.5 | 3.3.1 |
| --- | --- | --- |
| `/nacos/v1/ns/instance/list` | 200,老格式 `{name, groupName, hosts:[…]}` | **501**(接口已删) |
| `/nacos/v2/ns/instance/list` | 200,`{code:0, message, data:{…}}` | **404** |
| `/nacos/v3/client/ns/instance/list` | 404 | 存在(无 token → **403** `access denied`) |
| `/nacos/v3/client/ns/service/list` | 404 | **501**(3.x 的服务列表不在这个路径) |
| `/nacos/v3/auth/user/login` | 404 | 存在 |

四条结论:

1. **版本探测要认 403**。设计里原来写的「请求一次 v3 client 接口,返回 404 就是 1.x 或 2.x」不够——3.x 在没有 token 时返回的是 403。完整顺序:试 v3 client → 200 或 403 = 3.x;404 → 试 v2 列表 → 200 = 2.x,**403 也是 2.x**(开了鉴权、请求没带 token);404 → 按 1.x 走 v1。
2. **3.x 默认开鉴权**。3.3.1 的 `application.properties` 里 `nacos.core.auth.enabled=true`、`admin.enabled=true`、`console.enabled=true` 都是没注释掉的默认值。部署文档必须写清楚:3.x 的注册中心默认就需要账号密码。
3. **3.x 的容器必须设 `NACOS_AUTH_TOKEN`(base64)**,不设启动脚本直接 exit 255。这是 Nacos 自己的启动参数,和组件无关,但第一次部署一定会撞上。
4. **3.x 的 schema 里没有默认用户**,得先建账号;组件侧拿不到现成的 `nacos/nacos`。这一条同时影响实测阶段:3.x 容器起来之后得先建用户才能测鉴权路径。

另外一条对 `empty_grace_sec` 有影响的实测:**2.x 对「服务不存在」返回 200 + `hosts: []`**,和「服务存在但没有实例」在 HTTP 层长得一样。所以空实例只能靠二次确认(等 5 秒再拉)+ grace 期判断,不能靠状态码区分。

接口层面的源码核对记录(1.4.8 / 2.5.5 / 3.3.1 的 controller、鉴权过滤器、版本探测规则)另见 `probes/s-01-nacos-instance-list.md`。

**Java 客户端(nacos-client)怎么用,以及核对过的坑**

下面每条都对着 `nacos-client` 的源码读过(3.3.1 和 2.5.5 各读一遍,结论一致或已注明)。

| 事实 | 结论 |
| --- | --- |
| 空实例列表会不会推事件 | 会。`ServiceInfoHolder.processServiceInfo` 只在 `hosts == null` 时忽略推送;`hosts` 是空数组时照样发 `InstancesChangeEvent`。所以服务缩到 0 个实例时我们能收到「变了」信号,再由 `empty_grace_sec` 决定什么时候摘。**前提是 `namingPushEmptyProtection` 保持默认 false**:这个开关打开后,空列表和校验不通过的列表会被忽略、客户端保留旧缓存,我们就收不到空的信号了 |
| 登录失败会不会在建客户端时抛异常 | 不会。`NacosClientAuthServiceImpl.login` 把异常 catch 住只打日志,密码错了 `NamingService` 照样建得起来。**所以新增注册中心时必须由我们自己验凭据**:自己发一次登录请求 + 一次真实实例查询,失败就返回 422 |
| token 会不会自动刷新 | 会。`NamingClientProxyDelegate` 建客户端时登录一次,之后每 5 秒调一次 `login`,内部按 token 的 TTL 决定真正续期的时间 |
| 3.x 客户端调哪个登录接口 | 先 `/v3/auth/user/login`,只有服务端返回 404 或 501 才退回 `/v1/auth/users/login`。2.5.5 只有 `/v1/auth/users/login` |
| 断线后会不会自动重新订阅 | 会。gRPC 连接断开时把订阅标成未注册,`NamingGrpcRedoService` 的定时任务(默认 3 秒一轮)会重发订阅 |
| 能不能退订 | 能。`unsubscribe` 会先在客户端里注销重订记录,再发 `subscribe=false` 的 gRPC 请求。Go SDK 那边有个退订会丢重订记录的问题,Java 这边没有。**要实测一件事**:在同一个客户端上退订一个服务后,别的服务的推送是否照常 |
| 一个客户端的成本 | 一个 `NamingService` 会起鉴权、重订、后台更新、gRPC 事件循环、磁盘缓存等若干线程,并注册 NotifyCenter 事件。**按(注册中心, namespace)共用一个客户端,不要按服务各建一个** |
| 客户端的磁盘缓存目录 | `JM.SNAPSHOT.PATH` 指定的目录,没设就是 `${user.home}/nacos/naming/{namespace}`。要指到数据目录,并按注册中心设 `namingCacheRegistryDir` 区分,免得两个注册中心的同名 namespace 撞在一起 |
| 客户端的日志 | 2.5.5 和 3.3.1 的 `NacosLogging` 都是「找不到日志适配器就打进应用日志」,所以客户端日志会进我们的 Logback。不需要单独的日志目录 |
| 客户端自带指标 | 3.x 有 `enableClientMetrics`(默认 true),会把客户端自己的 Micrometer 指标注册进来。想干净就设 false |

**选哪条客户端版本线**

`com.alibaba.nacos:nacos-client` 一个坐标只能用一个版本。两条候选:

| 候选 | 支持的注册中心 | 说明 |
| --- | --- | --- |
| 2.5.5 线 | 2.x、3.x | 2.x 客户端连 3.x 服务端是官方支持的。1.x 不用客户端,只轮询 |
| 3.3.x 线 | 3.x 为主,连 2.x 服务端可用但用不了 3.x 特性 | 是主线,新特性先到这里 |

默认候选:**2.5.5 线**(覆盖面最广,2.x 和 3.x 服务端都能连)。这条只是通知通道,换成哪条都不影响第 8 节的同步逻辑。实测阶段拿两个版本各连一次 2.5.5 和 3.3.1 的服务端,哪条稳用哪条。

**通道怎么选**

- `transport` 填了 `push` 或 `poll` 就按它。填 `auto`(默认)看 `version`:2.x、3.x 走 gRPC 通知,1.x 走轮询。
- `version` 没填就探测,结果写回 `version`。规则(已实测定稿):请求一次 v3 client 接口 → 200 或 403 是 3.x;404 再请求一次 v2 列表 → 200 或 403 是 2.x;404 按 1.x 走 v1。探测错只影响时延和通道:填成 3.x 而实际是 2.x,拉实例 404,状态 `error`,不会写 Kong;填成 1.x 而实际是 2.x,走轮询,慢一点,结果一样。
- gRPC 连接按(注册中心, namespace)共用一个 SDK 客户端,`addresses` 传给它。不同注册中心不共用连接。
- 一个注册中心或 Kong 集群出问题,只影响挂在它上面的订阅。

**订阅和退订的动作**(Java 版与 Go 版不同的地方)

| 动作 | 做什么 |
| --- | --- |
| 订阅里加一个服务 | 在对应的 `NamingService` 上 `subscribe(service, group, listener)`;listener 只做「把服务名塞进队列」 |
| 订阅里去掉一个服务 | `unsubscribe(service, group, listener)`,并把队列里残留的服务名丢弃 |
| 一个(注册中心, namespace)上的服务全没了 | `shutDown()` 掉这个 `NamingService`,释放连接和线程 |
| 停用或删除整条订阅 | 同上,先退订再关客户端 |

## 10. Kong 写入规则

| 情况 | 动作 |
| --- | --- |
| upstream 不存在、期望非空 | 新建:名字加 `upstream_config`,打标签 `nacos-sync` 和 `nacos-sync:<订阅名>` |
| upstream 不存在、期望为空 | 不建。等真的有实例再说(名字写错时不会留下空 upstream) |
| upstream 是本组件新建的,`upstream_config` 改了 | 改 upstream 配置 |
| upstream 是接管来的 | 先 `GET` 读出它现有的 `tags`,合并后 `PATCH` 回去(`PATCH` 的 `tags` 是整体替换,只带自己的标签会把别人打的标签冲掉);之后只写 target。不改它原来的配置,算法、健康检查都保留 |
| 新地址 | `POST /upstreams/{u}/targets`,带 `target`、`weight` |
| 改权重 | `PATCH /upstreams/{u}/targets/{id}`,带 `weight` |
| 实例下线 | `DELETE /upstreams/{u}/targets/{id}`,把这个地址的记录删掉 |
| 停用或删除订阅 | 什么都不动 |

**写一个地址**

1. 地址在刚才读到的列表里:PATCH 它的权重,`id` 用列表里的。
2. 不在列表里:POST。
3. POST 返回 409:两步之间有人加了这个地址。重读列表,回到第 1 步。
4. PATCH 返回 404:有人删了这个地址。回到第 2 步。
5. 只重来一次,还不行就留给下一轮。

**删一个地址**

1. `DELETE /upstreams/{u}/targets/{id}`,`id` 用列表里的。
2. 返回 404:别人已经删了,当作完成。

**写 Kong 的保护**

| 项 | 规则 | 原因 |
| --- | --- | --- |
| 并发 | 每个 Kong 集群最多 4 个并发请求 | 别把 Admin API 压垮 |
| 超时 | 单个请求 10 秒 | 慢的集群不拖住整个订阅 |
| 重试 | 连接错误和 5xx 重试一次,4xx 不重试 | 4xx 重试没有意义(409 / 404 走上面的两步重来) |
| 401、403 | 停写这个集群 60 秒并告警,之后自动再试 | 凭据失效时反复重试只会刷日志,换凭据不用重启 |
| 限速 | 第一批不做令牌桶 | 一轮只在有差异时写,量很小;压测发现不够再加 |

**Kong 这边的实际行为**

- Kong 3.x 里一个地址只有一条记录。重复 POST 返回 409,PATCH 原地修改,不新增记录;DELETE 把这条记录删掉,之后同一个地址可以重新 POST(201),流量约 0.3–0.4 秒内恢复(阶段一实测)。
- Kong 2.8.1 上一个地址也只有一条记录,同一地址再 POST 是原地更新(200,不是 409),`DELETE` 是物理删除、删掉之后没有更早的记录生效(实测,见 `docs/evidence/kong-2.8.1-targets.md`)。所以 2.x 不是追加式,`DELETE` 在 2.x 上也能用;第一批只支持 3.x 是范围决定(owner 2026-11-30 定),不是 2.x 下不了线。2.x 真正要补的差异见第 17 节。
- `GET /upstreams/{u}/targets` 返回每个地址的记录,权重为 0 的也返回,真正生效的是权重大于 0 的。本组件不写权重 0,离线的地址直接删记录。不带 `size` 每页 100 条,`size` 最大 1000,跟着返回的 `next` 翻到空为止。
- 全局的 `GET /targets` 在 3.x 已经停用,只能查 `GET /upstreams/{u}/targets`。
- 没有「一次替换全部 target」的接口,只能逐个写。
- 下线用 DELETE,不用权重 0(owner 2026-11-30 定:第一批只支持 Kong 3.x)。用权重 0 的话,每下线一个地址就多一行,一直留在列表里,实例每换一次 IP 列表就长一行。用 DELETE 之后,列表里就是期望的实例,没有「权重 0 算不算在线」的歧义。原来选权重 0 是照 2.x 源码推断「2.x 上 DELETE 会让更早的记录重新生效」;这条在 2.8.1 上实测不成立,保留 DELETE 是因为不留权重 0 的记录,不是因为 2.x。
- IPv6 地址 Kong 会改写成补零的小写形式。和期望比较之前先归一化,PATCH 和 DELETE 一律用列表里的 `id`。
- 不带请求体的 GET、DELETE 不要加 `Content-Type: application/json`,Kong 会返回 500。
- 多节点的 Kong(DB 模式):写入在接到请求的那个节点立即生效,其它节点靠轮询 `db_update_frequency` 同步,默认 5 秒(源码;未实测多节点)。
- upstream 名要过 Kong 的 `validate_name`:只用字母、数字、`-`、`.`、`_`(大写、下划线都合法),按点分段,每段不能以 `-` 开头或结尾,除末尾外不能有空段;不能是 IP,不能带端口。标签里不能有逗号和斜杠。

**Kong 数据面实测(3.0.1,2026-11-30,原始记录见 `docs/evidence/kong-dataplane-3.0.1.md`)**

| 场景 | 实测结果 |
| --- | --- |
| 新增 target 后多久开始接流量 | **36–52ms**(1–2 个请求就打到) |
| `PATCH weight=0` | **立刻不再接流量**,没有优雅摘流(150 个请求 / 1.9s,一次都没中) |
| `DELETE` target | **立刻不再接流量**,没有优雅摘流(150 个请求 / 1.8s,一次都没中) |
| upstream 下一个 target 都没有 | 数据面 **503** `failure to get a peer from the ring-balancer` |
| 新建 route 后立刻请求 | 偶发 **404** `no Route matched`(路由器缓存重建有延迟) |

三条对设计的影响:

1. **下线用 `DELETE`**(owner 2026-11-30 定),不「再追加一条权重 0 的记录」——后者在 Kong 3.x 直接 409。
2. **组件不做优雅摘流**:weight 0 和 DELETE 都不等在途请求结束。要「先摘后等再删」得自己排两步(先 PATCH weight=0 → 等 `drain` → 再 DELETE)。
3. **「实例全空」不是内部问题**:upstream 下一个 target 都没有,数据面就是 503。所以「马上摘」这个选项会真的把服务打成 503,默认取「等 5 分钟再摘」是有实测依据的。

`weight=0` 和 `DELETE` 在 3.x 上流量行为等价(都立刻停流量),差别在状态:权重 0 的记录留在 target 列表里,直到有人删它;DELETE 会把记录删掉。本版用 DELETE:不留记录,也不存在「权重 0 算不算在线」的歧义。原来选权重 0 的唯一理由是 2.x 兼容,2.8.1 实测后不成立。取舍记在附录 A「开工后按 owner 的决定改掉的点」。

**阶段一实测(2026-11-30,Kong 3.0.1 / 3.9.2 容器,各跑一次;amd64 镜像、Rosetta 仿真、机器负载高,数字只看相对关系)**

- 建 upstream 后立刻写 target:两版都是马上生效(3.0.1 171ms、3.9.2 111ms);隔 3 秒再写 target,首次接流量 3.0.1 3305ms、3.9.2 1050ms。**Admin API 返回 201 不等于数据面已经就绪**,所以第 8 节「先加后减」和失败重试都要留着。
- `PATCH weight` 0↔1:约 0.1 秒生效;`DELETE` 后同地址重新 POST(201),流量约 0.3–0.4 秒恢复。
- 同地址重复 POST 返回 409;IPv6 地址归一化,要按 `id` 操作(见上)。
- 一处未定原因的观察:3.0.1 上把全部 target 摘掉后再加 `[::1]:8001`,15 秒内没接流量(3.9.2 上 1177ms)。原因没定,不当设计输入;恢复实测后按 `probes/PROGRESS.md` 补对照(排除容器内 `[::1]` 是否可达、nginx worker 数,按状态码和 error.log 归类)。
- 结论:第 10 节的写法不用改;但别把「写完就绪」当保证,上线后看第一次真实切换。

记录:原始输出在 `probes/raw/07-kong-301.txt` 和 `probes/raw/07-kong-392.txt`,进度在 `probes/PROGRESS.md`。SQLite 那一项(WAL 一写多读不冲突、kill -9 不丢已提交数据、迁移要先查 `PRAGMA table_info` 再加列)结论是存储层可用、设计不用改,记录在 `probes/08-sqlite.md`。

**归属**

- 归属只在新建订阅时判定一次,之后同步器不再检查 Kong 上的标签。
- 新建订阅时,解析出的每个名字都会到 Kong 上查一次:
  - 不存在:新建。
  - 已经有订阅在管:409。
  - 带 `nacos-sync` 标签,但没有订阅在管(订阅删了留下的):直接接手。
  - 其它情况,也就是手工建的或别的工具建的:要用它必须显式写名字(第 11 节)并带 `adopt_existing: true`,否则 409。接管后原有的手工 target 会被删除,所以这一步必须是你明确要的。
- 本组件新建的 upstream 完全跟着 Nacos 走:不在期望里的 target,包括手工加的,都会被删除。要放手工 target,用别的 upstream。
- upstream 被人手工删了:下一轮对账重建并回填。

## 11. 命名与归属

`services` 有两种写法:

| 写法 | 例子 | upstream 名 |
| --- | --- | --- |
| 服务名列表 | `["demo-svc", "user-svc"]` | 按默认规则自动生成 |
| 服务名到 upstream 名的对应 | `{"demo-svc": "my-prefix.demo-svc"}` | 用你给的名字。想沿用现有的命名规则(比如带前缀)就用这种 |

- 默认名:`nacos.<注册中心名>.<namespace>.<服务名>`。group 不是 `DEFAULT_GROUP` 时是 `nacos.<注册中心名>.<namespace>.<group>.<服务名>`。
- 归一化:每段转小写,字母、数字、连字符以外的字符换成连字符,去掉每段开头和结尾的连字符。一段超过 63 个字符就截断,末尾加 6 位哈希。归一化后有空段的,拒绝创建订阅,返回 400。
- 自动生成的名字和同一个 Kong 集群里别的订阅解析出的名字撞了:拒绝创建,返回 409。要同时订阅这两个服务,给其中一个显式写名字。
- 你指定的名字只能用小写字母、数字、连字符和小数点,并且要过 Kong 的主机名规则。同一个 Kong 集群里已经有订阅在用的名字不能再用,返回 409。
- upstream 名在一个 Kong 集群里唯一,不同 Kong 集群可以同名。

## 12. 安全

- 组件自己的接口,包括指标接口,都要带 `X-API-Key` 请求头。值来自环境变量 `NKS_API_KEY`,读法和其它凭据一样(先环境变量,再凭据目录)。没配时,除了健康检查,所有接口一律返回 401。
- Kong 和 Nacos 的凭据只存名字,不存内容,接口的返回里也永远不会出现。
- 出站 TLS 默认校验证书。`tls_insecure_skip_verify` 只给自签证书的环境用,打开了会在状态接口里标出来。
- 网络:组件要能连到所有 Nacos(2.x、3.x 另需放行 gRPC 端口,即主端口加 1000)和所有 Kong 的 Admin API。组件自己的管理接口要放在受控网络里。
- 每一次写操作记一行审计日志:谁(来源 IP)、做了什么、对象名、结果。
- nacos-client 的日志里不会打印密码明文(源码里 `getInputParameters` 对 password 做了脱敏),但注册中心的地址和用户名会进日志,按内部日志规范处理。

## 13. 可观测性与运维

| 指标 | 含义 |
| --- | --- |
| `nks_reconcile_total{subscription, registry, result}` | 对账次数,`result` 是 `success` 或 `error` |
| `nks_reconcile_duration_seconds{subscription, registry}` | 每轮对账耗时 |
| `nks_last_success_timestamp{subscription, registry}` | 最近一次成功对账的时间。超过 90 秒没更新就该告警 |
| `nks_subscription_synced{subscription}` | 1 表示期望和实际一致 |
| `nks_targets{subscription, upstream, side}` | `side="desired"` 是期望实例数,`side="active"` 是 Kong 上在线的 target 数 |
| `nks_service_state{subscription, upstream, state}` | 每个服务当前的状态,当前状态的值是 1。直接按它告警「有服务是 `empty`、`drained` 或 `error`」 |
| `nks_kong_request_duration_seconds{kong_cluster, operation}` | 调 Kong Admin API 的耗时 |

服务的 `state` 有七种取值:

| 取值 | 意义 |
| --- | --- |
| `pending` | 刚创建或刚重启,还没有完成第一轮 |
| `synced` | 期望和实际一致 |
| `empty` | 期望为空,还在宽限期里等。`reason` 写原因:`no_instances` / `all_unhealthy` / `all_disabled` |
| `drained` | 宽限期到,已经按宽限期把 target 摘掉了 |
| `error` | 最近一轮对账失败,状态里有错误信息 |
| `unconfigured` | 凭据没有配置,没有发起连接 |
| `disabled` | 订阅被停用 |

进 `empty`(开始等宽限期)就告警:等 300 秒后才发现要摘空就太晚了。

**部署**:

- 一个 jar 或一个镜像,加一个数据卷(放 SQLite 和客户端缓存目录)。
- 配置全走环境变量:`NKS_API_KEY`(必填)、`NKS_LISTEN`(默认 `:8080`)、`NKS_DATA_DIR`(默认 `./data`)、`NKS_SECRET_DIR`、`NKS_LIST_TTL_SEC`(拉 Kong 列表结果的缓存,默认 60 秒)、`NKS_LOG_LEVEL`。
- 另有两个 JVM 系统属性要设:`JM.SNAPSHOT.PATH` 指到数据目录(客户端缓存),`nacos.logging.default.config.enabled` 按需要(默认走应用日志,不用改)。
- 第一批单副本。
- 换凭据:放在凭据目录文件里的,下一轮对账自动用新的;放在环境变量里的,要重启进程。

**组件挂了会怎样**:Kong 保留最后一刻的 targets,已有流量不受影响。实例变化不再反映,直到组件恢复。所以要监控 `nks_last_success_timestamp`。

**容量**(设计值,留一倍余量)

| 项 | 设计值 | 余量后 |
| --- | --- | --- |
| Kong 集群 / 注册中心 | 5 / 5 | 10 / 10 |
| 订阅 | 50 条 | 100 条 |
| 每条订阅的服务数 / 每个服务的实例数 | 20 / 50 | 40 / 100 |
| 每个 upstream 的 target 数 | 100 | 200 |

4000 个服务每 30 秒一轮,约每秒 133 轮,无差异时每轮只有 2 个请求;期望集在内存里约 40MB(目标堆 512MB)。三条对策:拉 Kong 列表的结果按 `NKS_LIST_TTL_SEC` 缓存(默认 60 秒),只在有变更怀疑时拉全量;写操作每个集群并发 4;各订阅的定时器错开,每轮之间加随机抖动。压测口径:100 条订阅 × 40 个服务 × 100 个实例,20 个实例同时上下线,看收敛时间以及 Nacos、Kong 的 CPU 和延迟。

**上线步骤**(只读模式排第三阶段,第一轮先用一个测试服务)

1. 部署组件,先不登记任何东西:`/actuator/health` 正常,`/actuator/prometheus` 有输出。
2. 登记 Kong 集群(新增时会连一次 Admin API),状态里的版本对。
3. 登记 Nacos 注册中心:版本、通道对,凭据验证通过。
4. 订阅先只挂一个测试服务,`GET /api/v1/subscriptions/{name}/status` 里能看到期望和实际。
5. 观察一个完整对账周期(30 秒),没有错误告警。
6. 剩下的服务按批次加,每批隔一个对账周期,每批之后核对 target 数。
7. 全部加完再观察一天:没有漂移告警,没有反复摘空。

**回退**

| 级别 | 做什么 | 生效时间 | 影响 |
| --- | --- | --- | --- |
| 1 | 停掉组件 | 立即 | 不再写 Kong,Kong 上已有的 targets 保留,流量照走 |
| 2 | 回退到上一版镜像 | 几分钟 | 配置在 SQLite 里,回退不丢 |
| 3 | 删掉某条订阅 | 立即 | 那个 upstream 和 targets 保留在 Kong 上,只是没人管了 |

最轻的一级不用改任何配置;第三阶段有了只读开关之后,它会是更轻的一级回退。

**备份和恢复**

- 备份对象:SQLite 文件、凭据目录、镜像版本。
- 用 `sqlite3 nks.db ".backup backup.db"`;直接拷文件在写入过程中可能拿到不一致的副本。
- 恢复:停组件 → 换回文件 → 起组件。起来后立即对账一轮,把实际状态修正成期望。

## 14. 测试与验收

**先做实测**(写正式代码之前)。Kong 这边的行为有源码和实测,Nacos 这边只跑过 2.5.5 的冒烟(见下面的进度)。

| 测什么 | 怎么测 | 结果决定什么 |
| --- | --- | --- |
| Java 客户端对 2.x、3.x | Nacos v2.5.5 和 v3.3.1 开鉴权。订阅回调;注册、注销、改权重、翻转健康状态;把 token 有效期调短看过期后能否恢复;重启 Nacos 容器后是否自动重新订阅;只剩一个实例时下线有没有回调;密码错了建客户端报不报错 | 通知这条路是否可靠;客户端版本线的取舍 |
| 客户端线程和资源 | 建 10 个(注册中心, namespace)组合,看线程数、内存、连接数 | 客户端要不要合并、要不要限制数量 |
| 退订 | 同一个客户端上订阅两个服务,退订其中一个,看另一个还推不推 | 订阅增删的实现 |
| 两条拉实例接口 | 在 v1.4.6、v2.5.5、v3.3.1 上,不鉴权和开鉴权各调一遍:`serviceName` 怎么传,`namespaceId=public` 怎么传,token 过期是不是 403,实例全部不健康时返回什么,服务不存在时返回什么,`enabled=false` 的实例返不返回 | 第 9 节「实例怎么拉」定稿 |
| Nacos 重启后列表空多久 | 停掉再起一个 Nacos,记录从恢复到实例重新出现的时间 | `empty_grace_sec` 的默认值合不合适 |
| 版本探测和 1.x | 对三个版本各请求一次 v3 client 接口,看状态码;对 v1.4.6 建 gRPC 客户端,看报什么错、多久失败 | 探测规则 |
| Kong 的 target 行为 | 本地 Kong 上建一个临时 upstream:DELETE 之后流量多久停、同一地址能否重新 POST(第一批的下线方式,重点);PATCH 改权重;IPv6 地址的写法;写入到代理生效的延迟。测完删除 | 第 10 节最终定稿(**主体已测,见第 10 节「阶段一实测」;对照测试待补**) |
| SQLite | WAL 模式下并发读写;进程被杀后重启不丢数据;迁移脚本重复执行不报错 | 存储层可用(**已测,设计不用改;迁移要先查列再加**) |

**进度(2026-11-30 09:35 按 owner 要求暂停)**:Kong 的 target 行为、SQLite 两项做完;Java 客户端只跑了 2.5.5 带鉴权的冒烟;其余没开始。记录、容器重建命令和恢复顺序见 `probes/PROGRESS.md`。之前的数字各只有一次(镜像 amd64、Rosetta 仿真、机器负载高),恢复后要补重复测量。

**再做端到端**

1. 用 API 新增两个 Kong 集群甲、乙,两个注册中心 A(3.x)、B(2.x)。状态接口显示各自的版本和通道。
2. 在甲上新增订阅(A,`public`,`demo-svc`):`nacos.a.public.demo-svc` 只出现在甲。
3. 在乙上新增同样的订阅:乙上出现同名 upstream,两边各是各的实例。
4. 在同一个 Kong 集群上,分别从 A 和 B 各新增一条 `demo-svc` 的订阅:得到两个 upstream,互不影响。
5. 新增订阅时指定的 upstream 名已被同一集群的别的订阅占用:返回 409。
6. 指定的名字在 Kong 上已存在、不是本组件新建的:没带 `adopt_existing` 返回 409,带了才接管。
7. 通过 Nacos OpenAPI 注册、注销实例,改权重,翻转健康状态,记录 Kong targets 跟上的耗时。2.x、3.x 应在 1 秒内,1.x 不超过一个轮询周期。
8. 把一个实例的权重改成 0:它的 target 被摘掉;改回来后加回。
9. 停掉 Nacos A:A 上的订阅状态变成 `error`,Kong targets 不变;B 上的订阅照常。恢复后自动追平。
10. 停掉 Kong 乙:乙上的订阅状态变成 `error`,Kong 甲不动,甲上的订阅照常。恢复后自动追平。
11. 往归订阅管的 upstream 手工加一个 target:下一轮对账被删除。
12. Nacos 上服务缩到 0 个实例:状态变成 `empty`,等满 `empty_grace_sec` 后 targets 全部摘除。等待期间实例回来,就不摘。
13. Nacos 上服务的实例全部翻成不健康:服务显式建过、设了保护阈值时 targets 不变;没设阈值时期望为空,先 `empty`、进宽限期,到期后摘除、状态 `drained`。两种都要断言。
14. 停用、删除订阅:同步停止,upstream 保留。
15. 重启组件:订阅从 SQLite 恢复,启动后立即对账。
16. 经 Kong 代理验证流量只打到在线实例。
17. 版本矩阵:Nacos 1.4.6、2.5.5、3.3.1 × Kong 3.0.1、3.9.2,把上面 16 条跑一遍(2.x 按 owner 的决定放第二批,不在这轮)。你线上的版本不在里面的话告诉我,加进去。

**质量门禁**

- `mvn verify` 通过,JaCoCo 覆盖率不低于 80%。
- Checkstyle/Spotless 或同类的格式和静态检查没有告警。
- 单个文件不超过 800 行,单个函数不超过 50 行。
- 作者不自审:每个 PR 由另一个 worker 独立审查。

**需求追溯**

| 需求 | 设计在哪 | 端到端场景 |
| --- | --- | --- |
| F1 登记 Kong 集群 | 第 6、7 节 | 1 |
| F2 登记注册中心 | 第 6、7、9 节 | 1 |
| F3 订阅增删改停 | 第 7 节 | 14 |
| F4 实例同步 | 第 8、9 节 | 2、7、8、11、16 |
| F5 权重同步 | 第 6、8 节 | 8 |
| F6 自动命名 | 第 11 节 | 2、5 |
| F7 接管 | 第 10 节 | 6 |
| F8 状态查询 | 第 7、13 节 | 15 |
| F9 手动对账 | 第 7 节 | — |
| F10 指标和健康检查 | 第 13 节 | 代码审查 |
| N1 不误删 | 第 8 节保护规则、第 9 节 | 9、12 |
| N2 隔离 | 第 8 节 | 9、10 |
| N3 可观测 | 第 13 节 | 15 |
| N4 凭据不落库 | 第 6、12 节 | 代码审查 |
| N5 可重复 | 第 8 节 | 15 |
| N6 质量门禁 | 本节 | 门禁 |

## 15. 实施计划

| 阶段 | 内容 | 产出 |
| --- | --- | --- |
| 实测 | 第 14 节「先做实测」的八项 | 探针代码和实测记录。定下客户端版本线、两条拉实例接口、`empty_grace_sec` 的默认值、探测规则 |
| 骨架和同步引擎 | 工程、配置、日志、指标;Nacos 的两种客户端;Kong 客户端;同步器。先用测试里的订阅定义驱动,还不接管理 API | 对本地 Kong 验证通过 |
| 管理面 | 三类对象的增删改查、SQLite、命名和归属校验、状态接口、API Key | 管理 API 可用 |
| 端到端和交付 | 第 14 节的 17 条场景、版本矩阵、Dockerfile、README、LICENSE、CI | 可部署的镜像 |

每个阶段一个 worker、一个 PR。每个 PR 由另一个 worker 独立审查。合并由你决定。

实测在本机用 Docker 跑 Nacos(1.4.6、2.5.5、3.3.1)和 Kong(3.0.1、3.9.2)的容器,并在本地 Kong 上建临时 upstream,测完删除。镜像都已经拉过(amd64,靠仿真跑)。2026-11-30 09:35 起按 owner 要求暂停(Docker 先停),恢复顺序见 `probes/PROGRESS.md`。

## 16. 风险与退路

| 风险 | 应对 |
| --- | --- |
| Java 客户端的行为和源码推断不一致 | 只当通知用,最坏是通知晚了,有 30 秒定时对账兜底。实测第一关就会暴露 |
| 客户端版本线选错 | 换版本只影响通知通道,第 8 节的同步逻辑不用改 |
| 一个(注册中心, namespace)一个客户端,资源开销大 | 先量(线程数、连接数),必要时合并 namespace 或加限制 |
| 客户端写磁盘到容器里不可写的目录 | `JM.SNAPSHOT.PATH` 指到数据目录 |
| v3 client 接口在真实的 3.x 上表现和源码不一致 | 源码里 3.0.0 起就有,没实测过。实测第一关就会暴露 |
| 保护阈值只对显式建过的服务生效 | 没设阈值的服务,实例全部不健康时期望为空,按宽限期摘除(状态 `empty` → `drained`),进宽限期就告警。要「全不健康也保留」是第二批的显式开关 |
| 集中部署是单点 | 第一批单副本加监控。多副本放第二批 |
| 1.x 只有轮询 | 延迟最多一个轮询周期,默认 10 秒 |
| 凭据集中 | 不落库、受控网络、API Key 必填、审计日志 |
| 升级组件影响所有 Kong 集群 | 升级期间 Kong 保留最后一刻的 targets,流量不断 |
| 线上有 Kong 2.x 的集群 | 第一批只支持 3.x:登记时读到不是 3.x 就拒绝(422),这是范围决定。2.x 放第二批,接入前要补:POST 已存在返回 200、翻页的 `next` 是数字 offset 且边翻边写会漏行、未知 upstream 上 POST target 返回 500、数据面生效最多约 1 秒;2.2 以前的版本没测 |
| Kong 是 Enterprise,并且用了 default 以外的 workspace | 第一批没有 workspace 字段。是这种情况的话,`kong_clusters` 要加一个 `workspace` 字段 |
| 许可 | 新仓库 Apache-2.0。只参考思路,不复制代码。移植 Higress 或 discovery-syncer-python 的代码时,保留它们的许可声明 |

退路:实测发现客户端这条路绕不开,就把通知通道整个换成 HTTP 轮询(`transport=poll`)。延迟变成轮询周期,其它设计不用改。

**故障分析**(一条总原则:读不到就是不动;所有「少同步一会儿」都比「错删一批 target」好)

| 故障 | 会不会错删流量 | 组件怎么处理 | 人要做什么 |
| --- | --- | --- | --- |
| Nacos 整体重启 | 会,立刻摘就会 | 空结果先 5 秒复查,进宽限期;宽限期内恢复就取消 | 宽限期按实测调 |
| Nacos 长时间不可用 | 不会 | 拉取失败,不动 Kong,退避重试 | 修 Nacos |
| Nacos 数据丢了(实例没了但进程在) | 会 | 同「整体重启」 | 同上 |
| 实例地址被复用(pod IP 复用) | 不会,但可能打到别的服务 | 宽限期内会保留旧地址 | 宽限期别设太大;地址复用快的环境用 -1 加告警 |
| 实例进程崩了,Nacos 还没标不健康 | 不会 | 还按健康算,Kong 也会继续发 | 想更快就开 Kong 的健康检查 |
| 实例全部不健康 | 看有没有设保护阈值 | 设了:接口返回全部健康,target 不摘;没设:期望为空,先 `empty` 后 `drained` | 知道这个差别;进宽限期会告警 |
| 组件进程挂了 | 不会 | 停了就不写,Kong 上已有的不变 | 重启组件,或等定时对账补上 |
| 组件写错了(写了不该摘的) | 已经发生 | 下一轮对账会纠正 | 先停组件或删订阅 |
| 凭据失效 | 不会 | 401/403 → 停写 60 秒并告警 | 换凭据,不用重启 |
| Kong Admin API 不可用 | 不会 | 写失败退避,不动已经在写的 | 修 Kong |
| Kong 集群整体挂了 | 不会 | 拉实际失败,不写 | 修 Kong |
| 别人写了同一个 upstream | 可能 | 下一轮对账覆盖回去,并记漂移告警 | 分清谁该管,或换个 upstream 名 |
| SQLite 损坏 | 不会 | 启动失败,不启动 | 用备份恢复 |
| 磁盘满 | 不会 | 写日志失败 | 清理 |
| 时间跳变 | 可能 | 宽限期不按墙钟判断,按「连续几轮」判断 | 无 |
| 两个实例同时跑(误部署双副本) | 可能 | 两边都写,权重来回改 | 第一批单副本;升级时确认只留一个 |

## 17. 第二批候选

- 多副本(存储换 Postgres,或 SQLite 加选主)。
- 通配符订阅整个 namespace。
- 一份订阅写多个 Kong 集群。
- 合并多个 Nacos 里同名服务的实例到一个 upstream。
- 命名模板。
- 按 metadata 把实例拆到不同 upstream,做灰度分组。
- 实例全部不健康时的额外保护:Nacos 服务没设阈值、又想「全不健康也保留 target」时,加一个显式开关。
- 删除订阅时顺带摘除或删除 upstream;清理带 `nacos-sync` 标签、已经没人管的 upstream。
- 支持 Kong 2.x:POST 已存在返回 200 要当已存在处理;翻页的 `next` 是数字 offset,边翻边写会漏行,要一次拿满;未知 upstream 上 POST target 返回 500;数据面生效最多约 1 秒(worker 事件 1 秒轮询)。2.2 以前的版本没测。
- Kong Enterprise 的 workspace、RBAC token。
- 管理界面、YAML 导入导出。
- 创建 Service、Route。
- 双向 TLS 的 Kong Admin API。

## 18. 工程结构与接口

```
pom.xml
src/main/java/io/github/wssaidong/nacossync/
  NacosKongSyncApplication.java
  api/            管理 API 控制器、请求/响应模型、API Key 过滤器、全局异常处理
  config/         配置属性类、环境变量映射、线程池与调度器
  domain/         KongCluster、Registry、Subscription、ServiceRef、Instance、Target、UpstreamConfig
  store/          SQLite 读写、SchemaMigrator(编号 SQL 脚本)、Repository 接口与实现
  manager/        SubscriptionManager:启停同步器
  sync/           Reconciler(对账器)、SyncEngine、ServiceState、退避
  naming/         UpstreamNaming:命名与归一化
  registry/       NacosInstanceSource(HTTP)、NacosNotifier(nacos-client)、RegistryVersionDetector、NacosCredentials
  kong/           KongAdminClient(实现 KongGateway)、TargetWriter(写一个地址)
  metrics/        指标定义
src/main/resources/
  application.yml
  db/migration/V1__init.sql ...
src/test/java/...            单元测试、集成测试(Testcontainers)
compose/                     本地联调用的 Nacos 和 Kong
docs/design.md               本文档
```

同步器只依赖下面两个接口。单元测试给它们换成假实现,不连真实的 Nacos 和 Kong。

```java
public interface InstanceSource extends AutoCloseable {
    // 变化通知:回调里只把服务名塞进队列
    void watch(String service, Consumer<String> changed);
    // 现拉实例:返回原始实例,过滤规则放在同步器里,方便测试
    List<Instance> listInstances(String service);
}

public interface KongGateway {
    void ensureUpstream(String name, UpstreamConfig config);
    Map<String, Target> listTargets(String upstream);
    void addTarget(String upstream, String target, int weight);
    void setTargetWeight(String upstream, String targetId, int weight);
    void removeTarget(String upstream, String targetId);
}
```

`InstanceSource.watch` 的回调参数是服务名。`listInstances` 返回原始实例。`Target` 带列表里的 `id` 和权重,`listTargets` 的键是归一化后的地址。

## 19. 依据分级

| 类别 | 涉及哪些结论 |
| --- | --- |
| 我读过源码 | Kong 3.0.1 和 3.9.0 的迁移脚本、`kong/db/dao/targets.lua`、`kong/api/routes/upstreams.lua`、自带的测试、`kong/tools/utils.lua` 的主机名规则;Nacos 服务端 3.0.0 到 3.3.1 的目录和接口;`nacos-client` 3.3.1 和 2.5.5 的 `ServiceInfoHolder`、`NamingClientProxyDelegate`、`SecurityProxy`、`NacosClientAuthServiceImpl`、`HttpLoginProcessor`、`NamingGrpcClientProxy`、`NamingGrpcRedoService`、`CacheDirUtil`、`NacosLogging` |
| 别人实测过 | Bug 调查在一次性容器上测的:Kong 3.0.1 和 3.9.2 的管理面规则(重复 POST 409、分页大小、PATCH 只传权重 200、DELETE 204、权重 0–65535、GET/DELETE 带错 Content-Type 500);Kong 3.0.1 的数据面行为(新增 target 36–52ms 生效、weight 0 与 DELETE 都立刻停流量、无 target 时 503、新建 route 偶发 404);Kong 2.8.1 的 target 语义(非追加式、同地址再 POST 原地更新 200、DELETE 物理删除、数据面最多约 1 秒);Nacos 2.5.5 与 3.3.1 的实例/服务/登录接口路径与返回结构、3.x 默认开鉴权、3.x 必须设 `NACOS_AUTH_TOKEN`、3.x 没有默认用户、2.x 对不存在的服务返回 200 + `hosts: []`。阶段一的实测 worker 也测了:Kong 3.0.1 / 3.9.2 的 target 增删改和数据面生效延迟、IPv6 归一化、SQLite WAL / kill -9 / 迁移、nacos-client 2.5.5 冒烟 |
| 只是推断,没测过 | Kong 多节点之间 `db_update_frequency`(默认 5 秒)的同步延迟;Kong 3.x 上 `PATCH /upstreams` 的 `tags` 是整体替换(按 schema 推断);Nacos 1.x 的 `serviceName` 写法;标签选择器组件不认 |
| 完全没跑过 | Nacos 1.x 的任何行为(容器建了没跑);`nacos-client` 3.3.x 连 2.x / 3.x 服务端的推送回调与断线恢复;保护阈值在真实服务端上的表现;Kong 2.0–2.7 的 target 行为;带鉴权时的版本探测和 token 过期后的 403 重登 |

## 20. 还要你定的

**只剩一件**:服务一个可用实例都不剩时,Kong 上的 target 怎么处理。在 Item 3 上选:

| 选项 | 行为 |
| --- | --- |
| 等 5 分钟再摘(建议) | Nacos 重启或抖动不会传到 Kong,代价是真正下线的服务多留 5 分钟失效地址 |
| 马上摘 | 5 秒复查仍为空就摘光。空结果误报时流量会短暂断掉 |
| 一直保留 | 只告警,人工清理。永不断流,但失效地址会一直留着 |

其余按本版开工。**开工状态(2026-11-30)**:公开仓库 `wssaidong/nacos-kong-sync` 已建(Apache-2.0;推送前扫过一遍,不含账号、密码、token、公司名、公司仓库路径、内网地址),Orca 项目 `nacos-kong-sync` 已登记,阶段一「实测」已开工并在 09:35 按 owner 要求暂停(Docker 先停),进度见 `probes/PROGRESS.md`,恢复等 owner 说。实测结论回填本文档和 `probes/`。

## 附录 A:开工记录与待定项

**项目落地**

| 项 | 值 |
| --- | --- |
| 本地项目路径 | `~/code/nacos-kong-sync`(owner 指定建在 `~/code` 下) |
| GitHub 仓库 | 已建:`https://github.com/wssaidong/nacos-kong-sync`(公开,Apache-2.0,main 已推)。推送前扫过一遍,不含账号、密码、token、公司名、公司仓库路径、内网地址。名字和许可要改随时说 |
| Orca 项目 | 已登记,项目名 `nacos-kong-sync`,id `d2b498a3-9f50-442d-a5d0-6d05d7ee26f9`。各阶段由 worker 在新工作区里做 |
| 本文档来源 | Item 3 的评论附件(2026-11-30 交付给 owner 的 Java 版全文) |
| 同仓库的其它文档 | `docs/design-full-2026-11-30.md` 是另一份更长的合并版(源码分析员产出),作参考件;`docs/verified-facts.md` 是源码核对结论;关系见附录 B |

**待 owner 拍板(不阻塞开工,实测阶段照做)**

| # | 问题 | 现状 | 建议 |
| --- | --- | --- | --- |
| 1 | 实例全空时 target 怎么处理 | 做成订阅参数 `empty_grace_sec`,默认 300 | 先按 300 实现,以后改参数不改代码 |
| 2 | 线上 Nacos 的实际版本 | 未知 | 实测阶段问 owner,矩阵里补上 |
| 3 | 线上 Kong 的实际版本、是否 Enterprise、是否有非 `default` 的 workspace | 版本已定:第一批只支持 Kong 3.x(2026-11-30)。是否 Enterprise、有没有非 `default` 的 workspace 仍未知 | 同上;有 workspace 就给 `kong_clusters` 加 `workspace` 字段 |
| 4 | 规模(几个 Kong 集群、几个注册中心、多少服务) | 未知 | 决定对账间隔和并发上限要不要做成可配 |

**开工后按 owner 的决定改掉的点**

| 议题 | 原来怎么写 | 现在 | 依据 |
| --- | --- | --- | --- |
| Kong 版本与实例下线 | 兼容 Kong 2.x,下线用权重 0 | 第一批只支持 Kong 3.x,下线用 `DELETE`;登记 2.x 集群返回 422 | owner 2026-11-30 在 Item 3 上选「只支持 Kong 3.x」。第 1、2、3、6、7、8、10、14、16、17、18 节已同步修改 |

**其它几份方案里与本版不同、但本版没采纳的点(记在这里,实现时不混着做)**

| 议题 | 别的方案 | 本版 | 理由 |
| --- | --- | --- | --- |
| 只读模式(`dry_run`) | 建议做成集群级开关 | 第一批不做,排第三阶段(附录 B) | 只读模式能降低第一次上线的风险,但要多一套「计划变更」的表达和指标。本版的等价保护是:拉不到就不写、空结果复查后再摘、归属只在建订阅时判定一次。若 owner 要,按集群级开关加:第 6 节 `kong_clusters` 加 `readonly` 专列(骨架 `V1__init.sql` 已按专列建),第三阶段和管理面一起做 |
| `adopt_existing` 的粒度 | 放在服务级 | 放在订阅级 | 订阅是一个整体,同一订阅里有的服务接管、有的不接管会让归属校验变复杂。owner 要改的话是「一条订阅拆成两条」 |
| 实例列表来源 | 2.x/3.x 也可用 SDK `getAllInstances(subscribe=false)` | 一律 HTTP 现拉 | 两套取数路径的行为差异更多,统一成一套更容易验证 |
| 回调线程 | 继承 `AbstractEventListener` 覆写 `getExecutor()` 把事件丢到自己的线程池 | 回调只做「把服务名塞进队列」 | 回调里不做 IO、不阻塞、不抛异常;真正的 IO 在对账线程里,回调线程被慢 IO 拖住的影响也就没了 |

**阶段一(实测)的产出要求**

`probes/` 下每项实测一份记录:命令、原始输出、结论。实测项见第 14 节的表格,结论回填到本文档相应章节(第 8、9、10 节),实测没过的先改设计再写代码。

## 附录 B:与 `docs/design-full-2026-11-30.md` 的关系

仓库里有两份完整设计。

| 文档 | 产出 | 定位 |
| --- | --- | --- |
| `docs/design.md`(本文件) | CCode | **开工依据**。owner 在群里收到的那一版(Java),第 14 节带八项实测清单,附录 A 是开工记录 |
| `docs/design-full-2026-11-30.md` | 源码分析员合并群里的四份方案 | **完整参考**。多了故障分析、容量与性能、上线运维流程、需求追溯、证据清单和名词表;主体沿用更早的 Go 修订版并翻成 Java |

两版的核心结论一致:只写 Upstream + Targets;期望 = `healthy` 且权重大于 0;新地址 POST、权重变化用 PATCH、下线用 DELETE(都按列表里的 `id` 操作);空结果先复查再按宽限期摘;只写有差异的;拉取失败不动 Kong。**冲突以本文件为准**;源码核对结论看 `docs/verified-facts.md`,实测结论看 `probes/`(阶段一)和 `docs/evidence/`(开工前的两组独立实测)。

另外:design-full 的 7.3(空结果)、8.5(保护阈值)、9.4(为什么用权重 0)三节已作废。8.5 按源码核对改成了本文件第 8 节「阈值只对显式建过的服务生效」;9.4 因 owner 定下第一批用 DELETE、且 2.8.1 实测推翻了「追加式」而作废;design-full 里的同类说法只作留档,以 `docs/evidence/kong-2.8.1-targets.md` 为准。

逐条差异与取舍(实现阶段按这一栏做)。「本文件」一列记的是合并前 design.md 的写法,合并后正文以「取舍」一栏为准(例如状态已改成七种、空结果参数已是三档):

| 议题 | 本文件 | design-full | 取舍 |
| --- | --- | --- | --- |
| 空结果参数 | `empty_grace_sec` 一个参数,默认 300 | 同一参数,取值 300 / 0 / -1 三档 | **采纳 design-full**:`-1` 表示永不摘、只告警,一个参数三种取值,不改结构 |
| 摘空后的状态 | 状态机 6 种 | 7 种,多一个 `drained` | **采纳**:`drained` 单独一种,便于区分「还在等宽限期」和「已经摘空」 |
| upstream 什么时候建 | 拉实际时发现没有就先建 | 第一个 target 要加时才建 | **采纳 design-full**:服务名写错时不会留下空 upstream |
| Kong 返回 401 / 403 | 没单独规定(按一般失败退避重试) | 这个集群停写 60 秒再试并告警 | **采纳 design-full**:鉴权问题重试没用,等 60 秒再试 |
| 只读模式 | 第一批不做 | 按 Kong 集群的 `readonly` 开关,状态接口列出待写变更 | **采纳,但排到第三阶段**:加 `kong_clusters.readonly` 专列(骨架已按专列建),和管理面一起做;Kong 客户端层先留接口 |
| 版本探测 | 一次 v3 client 接口,404 就是 1.x 或 2.x | v3 → v2 → v1 逐级试 | **采纳 design-full,并按实测修正**:3.x 无 token 时返回的是 **403** 不是 404,所以规则是「试 v3 client → 200 或 403 = 3.x;404 → 试 v2 → 200 = 2.x;404 → 按 1.x 走 v1」。实测记录见 `docs/evidence/nacos-versions-2.5.5-vs-3.3.1.md` |
| 撞名 | 归属冲突返回 409 | 同样 409 | 一致,不用改 |
| 写 target 的顺序 | 先按 `id` PATCH,地址不在列表里才 POST;POST 409 就重读列表再走一遍 | 同样 | 一致,不用改 |
