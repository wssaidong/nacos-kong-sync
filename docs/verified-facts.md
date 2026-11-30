# 源码级已核对事实(网关资讯跟踪员 · 2026-11-30)

这份是读源码核对过的清单,给阶段一「实测」当输入:已被源码钉死的结论不用再花时间试,剩下的才是必须实测的部分。

出处分三类:**源码确认**(我读过代码,给了文件和行号)、**别人实测**(别人测过,我只转述)、**仍需实测**(源码看不出来,必须跑)。

---

## 一、Kong 侧(官方源码树:Kong 3.0.1 与 3.9.0)

### 1.1 upstream 名的硬规则(源码确认)

`kong/db/schema/entities/upstreams.lua:17-29`(3.0.1 与 3.9.0 逐字相同):

```lua
local validate_name = function(name)
  local p = utils.normalize_ip(name)
  if not p then return nil, ... "; must be a valid hostname" end
  if p.type ~= "name" then return nil, ... "; no ip addresses allowed" end
  if p.port then return nil, ... "; no port allowed" end
  return true
end
```

主机名字符规则在 `kong/tools/utils.lua:923-949`(`check_hostname`,3.9.0 挪到 `kong/tools/ip.lua`):

- 允许字符:`[%d%a%-%.%_]+`,即字母、数字、`-`、`.`、`_`;**大写和下划线都合法**。
- 按 `.` 分段:每段不能以 `-` 开头或结尾;除最后一段外不能有空段。

对设计的直接影响:

- upstream 名里**不能塞端口**(端口只能进 target),命名归一化要保留 `_`,不要把 `_` 一律换成 `-`。
- 命名里带 namespace/group/service 三段时,任何一段都不能为空,也不能以 `-` 开头。

### 1.2 target 写入与删除的语义(源码确认 + 别人实测)

| 行为 | 结果 | 出处 |
| --- | --- | --- |
| 同一 upstream 下重复 POST 同一个 target | 3.x 返回 **409** | `targets.cache_key` 唯一约束(`kong/db/migrations/core/016_280_to_300.lua`),`kong/api/endpoints.lua:29`;Kong 自带测试 `spec/02-integration/04-admin_api/08-targets_routes_spec.lua:212-238` "fails to create duplicated targets" |
| 同上,Kong **2.8.1** | 就地更新返回 **200**,响应带 `Deprecation: true` | 源码分析员读 2.8.1 源码;**未实测** |
| `PATCH /upstreams/{u}/targets/{id}` 只传权重 | 200,**tags 保留** | Bug 调查实测(Kong 3.0.1 / 3.9.2) |
| `PATCH /upstreams/{u}` 带 tags | 200,但 tags 是**整体替换**,不是合并 | 同上 → 改标签必须先 GET 再合并,否则抹掉别人的标签 |
| `DELETE /upstreams/{u}/targets/{id}` | 204,物理删除;再删同 id → 404 | 同上 |
| 权重 0 的 target | 仍在 `GET /upstreams/{u}/targets` 列表里 | 同上 |
| target 不带端口 | Kong 默认用 **8000** | 同上 |
| IPv6 写法 | `"[2001:db8::1]:8080"` 被规范化成 `[2001:0db8:0000:...:0001]:8080`,**用原字符串去改会 404** | 同上 → 必须用列表里的 `id` |
| `GET /upstreams?size=5000` | **400** | 同上 |
| targets 列表分页 | 默认 100,`size` 上限 1000,要跟 `next` 翻页 | 同上;`page_for_upstream` |
| `GET`/`DELETE` 带 `Content-Type: application/json` 且 body 不是 JSON | **500** | 同上 → 探针别这么发 |
| 被动健康检查阈值 | 默认全 0(关闭) | `kong/db/schema/entities/upstreams.lua:76-95` |

### 1.3 结论对设计的影响

- 设计第 10 节「写一个地址」按附录 B 的选择走:**按列表里的 `id` 直接 PATCH**,不靠「先 POST 撞 409 再 PATCH」。
- 2.x 与 3.x 行为不同(2.x 重复 POST 是原地更新 200,3.x 是 409)。「2.x 的 target 记录只增不减」在 2.8.1 上实测**不成立**(一个地址一条记录,`DELETE` 物理删除,见 `docs/evidence/kong-2.8.1-targets.md`)。第一批目标版本是 3.x,2.x 只能算兼容项。

---

## 二、Nacos 服务端(公共仓库 `alibaba/nacos`,用 `gh api` 读的 tag 源码)

### 2.1 实例接口按版本分三条路(源码确认)

| Nacos 版本 | 实例列表接口 | 返回结构 |
| --- | --- | --- |
| 1.x / 2.x / 3.0–3.1 | `GET /nacos/v1/ns/instance/list` | `{"hosts":[…],"reachProtectThreshold":…,"protectThreshold":…}` |
| **3.2.0 起** | v1/v2 的 instance controller **已被移除**(`InstanceControllerV1/V2` 不再存在,只剩 `v3/*` 与 `OperatorMetricsV1Controller`) | — |
| 3.x | `GET /nacos/v3/client/ns/instance/list` | `{"code":…,"message":…,"data":[…]}` |

v3 client 接口的参数:`namespaceId`、`groupName`、`serviceName`、`clusterName`、`healthyOnly`。
路径常量:`UtilsAndCommons.INSTANCE_V3_CLIENT_API_PATH = V3_CLIENT_API_PATH + "/ns/instance"`,`V3_CLIENT_API_PATH = "/v3/client"`。

### 2.2 实例列表接口不返回 `enabled=false` 的实例(源码确认)

> **更正**:本节原先写「3.3.1 的 v3 接口返回全部实例(含 `enabled=false` 的)」,与源码相反。下面是对的说法(源码分析员指出,我重读了三个版本的源码确认)。

| Nacos 版本 | 接口 | 出处 | 结论 |
| --- | --- | --- | --- |
| 3.3.1 | `GET /nacos/v3/client/ns/instance/list` | `InstanceOpenApiController.java:144-146,164-166` → `InstanceOperatorClientImpl.java:211-213` → `ServiceUtil.java:302,327` | controller 固定传 `healthOnly=false`;operator 里 `enableOnly` 固定为 `true` → `enabled=false` 的实例**不返回**。Javadoc 原话:"This API will not return `enabled=false` instances" |
| 2.5.5 | `GET /nacos/v1/ns/instance/list` | `InstanceController.java:326-342` → `InstanceOperatorClientImpl.java:197-198` → `ServiceUtil.java:260,284` | 同样 `enableOnly=true`,**不返回** |
| 1.4.8 | `GET /nacos/v1/ns/instance/list` | `InstanceController.java:780-782` | 输出循环里 `if (!instance.isEnabled()) { continue; }`,**不返回** |

→ 对组件的影响:
>
> - **按 `healthy` 过滤是组件自己的事**(3.3.1 的 controller 把 `healthOnly` 固定成 `false`)。
> - **`enabled` 不用组件过滤**,服务端已经滤掉了。实例被设成 `enabled=false` 之后接口里看不到它,组件就会把它从 Kong 摘掉,这正是想要的行为。
>
> 实测情况:2.5.5 的 v1 list、3.3.1 的 v3 client list 已被别的探针确认不返回(`probes/s-01-nacos-instance-list.md`,源码分析员的 worker 记的);1.4.8 仍然只有源码。

### 2.3 保护阈值:实例全不健康时服务端会「全部当健康返回」——**只对显式建过的服务成立**(源码确认 + 别人实测)

先看前提,再看逻辑。

**前提(2.x / 3.x):服务要有元数据,保护阈值才生效。** `selectInstancesWithHealthyProtection` 的过滤器开头就是 `if (serviceMetadata == null) { return; }`(2.5.5 `ServiceUtil.java:188-190`,3.3.1 `:226-228`)。元数据由建服务、改服务的接口写入(`ServiceOperatorV2Impl.create/update` → `updateServiceMetadata`,2.5.5 `:85,94`,3.3.1 `:102,111`);`InstanceOperatorClientImpl` 里的注册、注销路径都不碰它。

| 服务 | 实例全不健康时接口返回什么 | 依据 |
| --- | --- | --- |
| 没有元数据(只用 SDK / OpenAPI 注册过实例) | **原样返回,`healthy=false`** → 组件按 `healthy` 过滤后是空 → 走空结果规则 | s-01 实测(2.5.5 / 3.3.1)+ 源码 |
| 有元数据(控制台或 API 建过服务,`protectThreshold` 哪怕是 0) | 全部标成健康返回 → target 不变 | s-01 实测(2.5.5 / 3.3.1,`protectThreshold=0` 与 `0.99` 两种)+ 源码 |
| 1.4.8 | 阈值是 `Service` 自己的字段(`Service.java:226`),没有元数据这一层 → 按源码对所有服务都生效 | 源码推断,未实测 |

→ **「全部不健康时不会摘 target」只对显式建过服务对象的服务成立。** 只注册过实例的服务,全不健康时组件看到的期望集就是空,`empty_grace_sec` 的复查 + 宽限因此是主路径,不是兜底。注意服务详情接口分不出这两种:没有元数据的服务查出来 `protectThreshold` 也是默认值 0(`ServiceOperatorV2Impl` 取不到元数据时用 `new ServiceMetadata()`)。
→ 3.x 的 v3 client 返回是平铺数组,**没有** `reachProtectionThreshold` 字段,组件分不清「真健康」和「保护阈值翻出来的健康」;2.x 的 v1 返回有这个字段(s-01 实测)。

**逻辑**(元数据存在时):

1.4.8(`InstanceController.java:748-759,770-782`)、2.5.5 与 3.3.1(`ServiceUtil.selectInstancesWithHealthyProtection`)三处的判断一致:

```java
float threshold = serviceMetadata.getProtectThreshold();
if (threshold < 0) threshold = 0F;
if ((float) newHealthyCount / allInstances.size() <= threshold) {
    filteredResult.setReachProtectionThreshold(true);
    filteredInstances = allInstances.stream().map(i -> { if (!i.isHealthy()) { i = deepCopy(i); i.setHealthy(true); } return i; })...
}
```

→ 一个实例都不健康时,Nacos 返回的是「全部实例、全部标成健康」。
→ 这种情况下组件**不会**摘掉 Kong 上的 target。设计第 14 节第 13 条(实例全部翻不健康 → targets 不变)说的就是这个,但它在 2.x / 3.x 上只对上面表里「有元数据」那一行成立,设计第 8 节要按这个前提改写。

算比例用的分母,两个版本线不一样(源码推断,未实测):

- 2.5.5 / 3.3.1:在「已经按 cluster 和 `enabled` 过滤完」的列表上算(3.3.1 `ServiceUtil.java:300-314`)。
- 1.4.8:在过滤 `enabled` **之前**的列表上算(`InstanceController.java:750`),输出时才跳过 `enabled=false`。
  → 1.4.8 上有一种边角情况:健康的实例全是 `enabled=false`、其余实例都不健康、保护阈值为 0 时,比例不触发保护,接口返回的列表里**只有不健康的实例**。2.x / 3.x 在同样情况下会触发保护。
  → 所以「空结果先复查、再等 `empty_grace_sec`」这条规则对 1.x 尤其不能省。

### 2.4 登录接口按版本(源码确认)

| 版本 | 登录接口 |
| --- | --- |
| 1.x / 2.x | `POST /nacos/v1/auth/users/login`(`@RequestMapping({"/v1/auth","/v1/auth/users"})` + `@PostMapping("/login")`) |
| 3.3.1 | 保留 v1 登录(注释写明 "V1 auth user API - login only"),另加 `POST /nacos/v3/auth/user/login`(`UserControllerV3`) |

官方客户端 3.3.1 的顺序(`HttpLoginProcessor.java:81-98`):**先试 v3,404/501 再回退 v1**。组件自己实现登录时照抄这个顺序。

### 2.5 版本探测用的状态接口(源码确认)

1.x/2.x:`GET /nacos/v1/console/server/state`;3.3.1:控制台是 `/nacos/v3/console/server/state`,核心是 `/v3/admin/core/state`。
→ 探测逻辑要按版本候选依次试,不能只探一个路径。

别人实测(s-01),3.3.1 上:

- `/nacos/v3/console/server/state` 在主端口 8848 上是 **404**(控制台跑在另一个端口)→ 探测只用主端口。
- `/nacos/v3/admin/core/state` 在主端口上是 200;`GET /nacos/v1/console/server/state` 是 404。
- 状态接口里 `auth_admin_request` 为 `true` 表示管理员还没初始化。开了鉴权的新实例没有默认账号,要先初始化:2.5.5 `POST /nacos/v1/auth/users/admin`,3.3.1 `POST /nacos/v3/auth/user/admin`。
- 3.3.1 上 v1 的命名接口(`…/v1/ns/instance`、`…/v1/ns/instance/list`)返回 **501**;v3 的接口只收表单参数,JSON body 是 400;`serviceName` 只认纯服务名 + `groupName` 参数(传 `DEFAULT_GROUP@@svc` 返回空数组)。
- token 放 query 或 header 等效;无 token、假 token 都是 HTTP 403。2.5.5 上 v3 client 接口是 404。

### 2.6 3.x 移除 UDP 推送(源码确认)

`InstanceOperatorClientImpl.listInstance` 里带 "[DEPRECATED] UDP push has been removed in Nacos 3.2.0" 的日志。

### 2.7 服务配了「标签选择器」时,HTTP 拉到的可能是全部实例(源码推断,未实测)

2.5.5 和 3.3.1 在算保护阈值**之前**,会先拿调用方 IP 跑一遍服务的选择器(3.3.1 `ServiceUtil.java:232-235`,2.5.5 `ServiceUtil.java:194-195`)。HTTP 拉实例时这个 IP 是:

| 版本 | HTTP 拉实例时的调用方 IP | 按源码推出来的结果 |
| --- | --- | --- |
| 3.3.1 v3 client | controller 传的 subscriber 是 `null` → 空串(`InstanceOpenApiController.java:164-166`,`InstanceOperatorClientImpl.java:213`) | 调用方没有标签 → 没有实例匹配得上 → 走「全不匹配就返回全部」(`LabelSelector.java:62-103`) |
| 2.5.5 v1 | `clientIP` 请求参数,不传就是空串(`InstanceController.java:334-340`) | 同上 |
| 1.4.8 v1 | `clientIP` 为空时**跳过**选择器(`InstanceController.java:707`) | 直接返回全部 |

`SelectorManager.select`(3.3.1 `:169-188`,2.5.5 `:158-174`)另有三处兜底也都返回全部:选择器为空、找不到 context builder、执行时抛异常。

→ 对组件的影响:配了标签选择器的服务,组件用 HTTP 拉到的很可能是**全部**实例,和带真实 IP 的普通客户端看到的不一样。
→ 设计里没有「按调用方标签过滤」这一项,所以第一批要写明「组件不认 Nacos 的标签选择器」,这类服务先不建议订阅;要不要支持,等实测确认后再定(已加进阶段一实测)。

---

## 三、`nacos-client` 3.3.1 的 API 面(源码确认)

| 事项 | 结论 |
| --- | --- |
| 订阅 | `NacosNamingService.subscribe(serviceName, groupName, listener)`(:503);带 cluster 的重载(:515);`NamingSelector` 版本(:530) |
| 退订 | `unsubscribe`(:550-581) |
| 取实例 | `getAllInstances` 多个重载(:246-289) |
| 关闭 | `NamingService.shutDown()` |
| 回调线程 | `AbstractEventListener.getExecutor()` 默认返回 **null**,`NamingListenerInvoker` 就在客户端线程上分发 → **回调里不要做重活**,只把服务名塞进队列 |
| 依赖 | Jackson 2(`com.fasterxml.jackson.core`)、Micrometer **1.15.11**(注释写明兼容 Spring Boot 3.5.x)、grpc-java 1.81.0、protobuf 3.25.5、`java.version` 17 |
| 3.x 的 HTTP 代理 | `NamingHttpClientProxy.queryInstancesOfService` 直接抛 `UnsupportedOperationException` → 3.x 不能用 SDK 的 HTTP 代理取实例,要么 gRPC,要么自己发 HTTP |

注意:客户端 3.3.1 的 `java.version` 是 17,和本项目 Java 21 目标不冲突。

---

## 四、与设计第 14 节八项实测的对应

| # | 实测项 | 源码已经钉死的部分 | 仍然必须实测的部分 |
| --- | --- | --- | --- |
| 1 | Java 客户端对 2.5.5 / 3.3.1 | 订阅/退订 API 形状、回调线程模型、依赖版本 | 2.5.5 带鉴权冒烟已过(注册、订阅、事件约 0.5 秒;回调在共享线程 `nacos.publisher-…InstancesChangeEvent` 上);还缺:token 过期后能否恢复;容器重启后是否自动重新订阅;只剩一个实例时下线有没有回调;密码错了建客户端报什么错 |
| 2 | 客户端线程和资源 | — | 10 个 (registry, namespace) 组合的线程数、内存、连接数 |
| 3 | 退订 | 退订有独立 API | 退订一个服务后,另一个服务还推不推 |
| 4 | 两条拉实例接口 | 路径、参数、返回结构、按版本分流、三个版本都不返回 `enabled=false`(2.2)、3.3.1 固定 `healthOnly=false`、保护阈值行为(2.3)、标签选择器的兜底(2.7) | 2.5.5 / 3.3.1 开鉴权那一半 s-01 已测(参数写法、服务不存在、`enabled=false`、保护阈值两种情况);还缺:不开鉴权的行为、token 过期是不是 403、1.4.x 全部、配了标签选择器的服务拉到的是全量还是过滤后的(复核 2.7) |
| 5 | Nacos 重启后列表空多久 | — | 从恢复到实例重新出现的实际时长(决定 `empty_grace_sec` 默认值) |
| 6 | 版本探测和 1.x | 三个版本的状态接口路径 | s-01 已测:3.3.1 上 v3 client 接口无 token → 403、`/v3/admin/core/state` → 200、gRPC 端口通;2.5.5 上 v3 client 接口 → 404。还缺:对 v1.4.x 建 gRPC 客户端报什么错、多久失败;1.x 的 token 放 header 是否被接受 |
| 7 | Kong target 行为 | 409/404/分页上限/标签整体替换/端口默认 8000/IPv6 规范化/weight 0 仍列出 | 阶段一已测(见 `probes/PROGRESS.md`):PATCH 改权重约 0.1 秒生效;weight 0 立刻停流量;DELETE 后同地址可再 POST(201),约 0.3–0.4 秒恢复。没测稳的:建 upstream 后 target 就绪的耗时(0.1–3.6 秒,波动大)、一次 IPv6 新 target 15 秒没接流量(原因未定) |
| 8 | SQLite | — | 阶段一已测(`probes/08-sqlite.md`):WAL 一写多读不冲突;kill -9 不丢已提交数据;裸 `ALTER ADD COLUMN` 重复执行报错,迁移要先查 `PRAGMA table_info` |

---

## 五、本机环境现状(2026-11-30 实测)

| 项 | 状态 |
| --- | --- |
| Nacos 镜像 | `nacos/nacos-server:v2.5.5`、`v3.3.1` **本机已有**;**没有 1.4.6** |
| Kong 镜像 | `kong:3.0.1-ubuntu`、`kong:3.9.2-ubuntu` 本机已有 |
| devcontainer 的 Kong(8001) | **当前没运行**,探针用一次性容器 + 高位端口(18001/18002)更干净 |
| Java / Maven | OpenJDK **21.0.6**(Corretto)+ Maven **3.9.9**,`JAVA_HOME` 已设 → 与设计的 Java 21 + Maven 一致 |
| 端口 | 8848 / 9848 / 9849 空闲;探针统一用 18848 / 19848 / 19849 避开默认值 |
| Docker | 29.4.0,可用 |

---

## 六、仍未验证、必须实测才能定稿的清单

1. Nacos 1.x / 2.x / 3.x 三个版本上实例接口的真实响应(参数写法、错误码)。2.5.5 / 3.3.1 开鉴权的那部分 s-01 已测;1.4.x 全部没测。
2. `nacos-client` 3.3.x 连 2.x 服务端的表现(客户端版本线取舍)。
3. `unsubscribe` 是否真的停止推送。
4. v3 client 接口是否在主端口上(还是在单独端口)。s-01 实测:3.3.1 上在主端口 8848。
5. 1.x 的 token 放请求头是否被接受。
6. Nacos 重启后实例列表空窗的时长。
7. Spring Boot 4 的依赖树与 `nacos-client` 3.3.x 的兼容性(Context7/codegraph 不可用时,用 `mvn dependency:tree` 验证)。骨架 worker 报告:Boot 4.2.0 × `nacos-client` 2.5.5 零冲突,gRPC / protobuf 已被 shade 进客户端 jar;3.3.x 客户端还没核。
8. Kong 除 `default` 之外的 workspace(Enterprise)。
9. 规模数据:实例数上限、每次对账耗时。
10. 服务配了标签选择器时,HTTP 拉实例接口实际返回什么(2.7 节只是读源码推出来的)。
11. token 真实过期后是不是 403、重新登录能否恢复(s-01 没调短 TTL)。

s-01 指的是 `probes/s-01-nacos-instance-list.md`(源码分析员的 worker 记的 2.5.5 / 3.3.1 实测记录)。本文只转述结论,原始输出看那份记录。

---

## 更正记录

| 日期 | 改了什么 | 原因 |
| --- | --- | --- |
| 2026-11-30 | 2.2 节:改成「三个版本都不返回 `enabled=false`」,原先写反了;2.3 节补了分母的差异;新增 2.7 节(标签选择器) | 源码分析员指出 2.2 节与源码相反,重读 3.3.1 / 2.5.5 / 1.4.8 三个 tag 的源码确认 |
| 2026-11-30 | 2.3 节:补上「保护阈值只对有元数据的服务生效」这个前提,原来写成对所有服务都成立;2.2 节、2.5 节、第四和第六节补了 s-01 的实测结果 | s-01 实测:纯实例注册的服务全不健康时原样返回 `healthy=false`;我回头读了源码,确认 `serviceMetadata == null` 时直接跳过保护逻辑 |
