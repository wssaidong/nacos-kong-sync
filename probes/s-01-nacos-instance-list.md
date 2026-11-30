# s-01 Nacos 拉实例接口实测(v2.5.5 / v3.3.1,开鉴权)

2026-11-30 · worker caisd1/nks-p0 · 设计第 14 节第 4 项「两条拉实例接口」的范围收缩版

> 分工说明:八项实测中 Kong target、推送通道、SQLite、Nacos 1.4.6 由另一 worker 负责(见本目录 `<序号>-<主题>.md` 系列)。本文件只覆盖已在跑的 v2.5.5 和 v3.3.1 两个一次性容器上的拉实例接口实测。探针为 curl 脚本,全部命令已内嵌在本文件里,未另存脚本文件。

## 环境

一次性容器,standalone,开鉴权,测完即删(容器 `nks-probe-255`、`nks-probe-331`,本地端口 38848/28848):

```bash
docker network create nks-probe-net   # 2.5.5 那次创建了网络;3.3.1 重启时未挂网络,不影响本机端口访问
docker run -d --name nks-probe-255 \
  -p 38848:8848 -p 39848:9848 -p 39849:9849 \
  -e MODE=standalone \
  -e NACOS_AUTH_ENABLE=true \
  -e NACOS_AUTH_TOKEN=<base64 48 字节测试密钥> \
  -e NACOS_AUTH_IDENTITY_KEY=<测试身份键> \
  -e NACOS_AUTH_IDENTITY_VALUE=<测试身份值> \
  nacos/nacos-server:v2.5.5
# 3.3.1 同上,端口 28848/29848/29849,镜像 nacos/nacos-server:v3.3.1
```

镜像来源:`nacos/nacos-server:v2.5.5`、`v3.3.1` 本机已有(arm64);v1.4.6 只有 amd64 manifest,不在本轮范围。

### 管理员初始化(实测发现,两个版本都一样)

开鉴权后,全新实例**没有**预置的默认账号,登录返回 `User nacos not found`(HTTP 500/v1、401/v3)。状态接口有标志:

```
GET /nacos/v1/console/server/state   →  {"auth_admin_request":"true", ...}   (2.5.5)
GET /nacos/v1/console/server/state   →  {"auth_admin_request":"true", ...}   (3.3.1,主端口 8848)
```

初始化管理员(3.0.0 起的机制,2.5.5 和 3.3.1 都可用,端点不同):

```
POST /nacos/v1/auth/users/admin?password=<密码>    →  200  (2.5.5)
POST /nacos/v3/auth/user/admin?password=<密码>     →  200  (3.3.1,响应回显 {"code":0,"data":{"password":"***","username":"nacos"}})
```

结论:**实测确认**。新容器鉴权开起来必须先走一次管理员初始化才能登录;组件新增注册中心时验凭据,遇到 `auth_admin_request` 未初始化的服务端,报 422 写明原因即可(设计第 6 节 F2 验收口径不变)。

## 登录与 token

命令(账号密码为本轮一次性测试值,下同,输出里已打码):

```bash
curl -X POST http://localhost:38848/nacos/v1/auth/users/login \
  -H 'Content-Type: application/x-www-form-urlencoded' -d 'username=<user>&password=<pass>'
curl -X POST http://localhost:38848/nacos/v3/auth/user/login ...    # 同参数
```

| 版本 | v1 登录 | v3 登录 | 登录响应 |
| --- | --- | --- | --- |
| 2.5.5 | 200 | 404 | `{"accessToken":"***","tokenTtl":18000,"globalAdmin":true,"username":"nacos"}` |
| 3.3.1 | 200 | 200 | 同上 |

token 放哪都行(**实测确认**),query 参数和请求头等效:

```
GET /nacos/v1/ns/instance/list?serviceName=probe-svc&accessToken=***        → 200
GET /nacos/v1/ns/instance/list?serviceName=probe-svc  + 请求头 accessToken: ***  → 200
```

失败码都是 403(**实测确认**):

```
不带 token:  HTTP 403  {"timestamp":...,"status":403,"error":"Forbidden","message":"user not found!","path":"..."}   (2.5.5 v1)
假 token:    HTTP 403  {... "message":"token invalid!" ...}                                                          (2.5.5 v1)
不带 token:  HTTP 403  {"code":10001,"message":"access denied","data":"Code: 401, Message: User not found!..."}      (3.3.1 v3)
假 token:    HTTP 403  {"code":10001,"message":"access denied","data":"Code: 401, Message: token invalid!."}        (3.3.1 v3)
```

token 过期是否 403、过期后重新登录能否恢复:**仍未验证**(本轮未把服务端 TTL 调短;由八项实测的 worker 覆盖)。

## 拉实例的路径、参数、返回结构

### 2.5.5(v1 接口)

注册(表单参数;`ephemeral=false` 才能在 OpenAPI 上手工控制 healthy 字段):

```bash
curl -X POST http://localhost:38848/nacos/v1/ns/instance \
  -d 'serviceName=probe-svc&groupName=DEFAULT_GROUP&namespaceId=public&ip=10.53.0.1&port=8001&weight=2&healthy=true&enabled=true&ephemeral=false'   # 200 ok
```

注册矩阵(w=权重):`.1:8001 w2 h+e+`、`.2:8002 w1 h+e+`、`.3:8003 w5 h+e-`、`.4:8004 w9 h-e+`、`.5:8005 w1 h-e+`、`.6:8006 w1 h-e+`(h/e 表示 healthy/enabled)。

拉取:

```
GET /nacos/v1/ns/instance/list?serviceName=probe-svc[&groupName=DEFAULT_GROUP&][&namespaceId=public][&accessToken=***]
```

原始返回(节选,未鉴权版被 403,以下为带 token):

```json
{"name":"DEFAULT_GROUP@@probe-svc","groupName":"DEFAULT_GROUP","clusters":"","cacheMillis":10000,
 "hosts":[{"instanceId":"10.53.0.4#8004#DEFAULT#DEFAULT_GROUP@@probe-svc","ip":"10.53.0.4","port":8004,
   "weight":9.0,"healthy":false,"enabled":true,"ephemeral":false,"clusterName":"DEFAULT",
   "serviceName":"DEFAULT_GROUP@@probe-svc","metadata":{}, ...}, ...],
 "lastRefTime":1795999010814,"checksum":"","allIPs":false,"reachProtectionThreshold":false,"valid":true}
```

参数写法矩阵(**实测确认**,全部 200,返回同一组实例):

| 写法 | 结果 |
| --- | --- |
| 纯服务名(不传分组) | 按 `DEFAULT_GROUP` 返回 |
| `serviceName=DEFAULT_GROUP@@probe-svc` | 同上 |
| `groupName=DEFAULT_GROUP` 参数 + 纯服务名 | 同上 |
| 显式 `namespaceId=public` | 同不传 |

- serviceName 分组写法:`分组名@@服务名`,**实测确认**(此前是源码推断)。
- namespaceId=public 显式传与不传等效,**实测确认**。

**enabled=false 的实例不返回**(**实测确认**):注册了 `.3:8003 enabled=false healthy=true`,首次列表返回的 hosts 里只有 `.1 .2 .4 .5 .6` 五个,`.3` 不在;healthy=false 的实例(`.4 .5 .6`)照常返回、带真实 healthy 标志。即 **2.5.5 的 v1 list 默认就把 enabled=false 滤掉**(响应里的 `"allIPs":false` 与此相关,未展开验证该参数)。

服务不存在(**实测确认**):HTTP 200,空 hosts,不报错:

```json
{"name":"DEFAULT_GROUP@@no-such-svc-probe",...,"hosts":[],"reachProtectionThreshold":false,"valid":true}
```

v3 client 接口在 2.5.5 上(**实测确认**):注册和列表都是 404(路径不存在):

```
POST /nacos/v3/client/ns/instance      → 404 (Not Found, Spring 默认 404 body)
GET  /nacos/v3/client/ns/instance/list → 404
```

### 3.3.1(v3 client 接口)

**v1 命名接口已删**(**实测确认**):`POST /nacos/v1/ns/instance`、`GET /nacos/v1/ns/instance/list` 返回 **HTTP 501**(不是 404;Spring 对已映射但未实现的路由返回 501)。`GET /nacos/v1/console/server/state` → 404。

**v3 client 接口在主端口 8848 上**(**实测确认**,此前是源码推断):`GET /nacos/v3/client/ns/instance/list` 直接打 8848 映射端口 200;版本探测用的 `/nacos/v3/admin/core/state` 也在主端口(200)。3.3.1 的 console 在独立端口 8080,`/nacos/v3/console/server/state` 在 8848 上是 404——探测不要用 console 路径。

注册(**实测确认**:v3 client 接口只收表单参数,JSON body 是 400):

```
POST /nacos/v3/client/ns/instance?accessToken=***   -d '...同 v1 表单...'      → 200 {"code":0,"data":"ok","message":"success"}
POST /nacos/v3/client/ns/instance?accessToken=***   -H 'Content-Type: application/json' -d '{...}'  → 400
```

拉取(响应是平铺实例数组,**没有服务级字段**):

```
GET /nacos/v3/client/ns/instance/list?serviceName=probe-svc&groupName=DEFAULT_GROUP&namespaceId=public&accessToken=***
→ 200 {"code":0,"data":[{"clusterName":"DEFAULT","enabled":true,"ephemeral":false,"healthy":false,
   "ip":"10.53.0.7","port":8007,"serviceName":"DEFAULT_GROUP@@probe-unhealthy-svc","weight":1.0, ...}],"message":"success"}
```

- `serviceName` 传纯服务名 + `groupName` 参数(**实测确认**);传 `DEFAULT_GROUP@@probe-svc` 返回**空数组**(分组前缀写法在 v3 接口不生效,服务名被按字面处理)。
- `namespaceId=public` 显式传(**实测确认**,等效不传)。
- token query / header 均可(同 v1,实测确认)。
- **enabled=false 的实例不返回**(**实测确认**,且与保护阈值无关,见下):`.3:8003 enabled=false healthy=true` 在两种场景下都不出现:(a) 隐式服务、无元数据;(b) 显式建服务 + protectThreshold=0.99。其余 5 个 enabled=true 的实例(含 healthy=false 的)照常返回。
- 服务不存在(**实测确认**):HTTP 200,`{"code":0,"data":[],"message":"success"}`,语义与 v1/v2 的空 hosts 一致。

## 保护阈值:全部实例不健康时返回什么

这是本轮**最重要的新事实**,推翻了「纯实例注册的服务也会触发保护阈值」的预设。

场景:服务里只注册一个 `healthy=false` 的实例(protectThreshold 取默认 0),直接拉列表:

| 版本 | 接口 | 服务元数据 | 返回 |
| --- | --- | --- | --- |
| 2.5.5 | v1 list | 无(纯实例注册) | `healthy:false`,`reachProtectionThreshold:false` — **保护没触发** |
| 3.3.1 | v3 list | 无(纯实例注册) | `healthy:false` — **保护没触发** |
| 2.5.5 | v1 list | 有(`POST /nacos/v1/ns/service`,`protectThreshold=0`) | `healthy:true`,`reachProtectionThreshold:true` — 保护触发 |
| 2.5.5 | v1 list | 有(`protectThreshold=0.99`) | `healthy:true`,`reachProtectionThreshold:true` |
| 3.3.1 | v3 list | 有(v3 admin 建服务,`protectThreshold=0`) | `healthy:true` — 保护触发 |

原始输出(2.5.5,隐式服务,全部不健康):

```json
{"name":"DEFAULT_GROUP@@probe-unhealthy-svc","hosts":[{"ip":"10.53.0.7","port":8007,"weight":1.0,
 "healthy":false,...}],"reachProtectionThreshold":false,"valid":true}
```

原始输出(2.5.5,显式建服务 protectThreshold=0,同样一个 unhealthy 实例):

```json
{"name":"DEFAULT_GROUP@@probe-protect0-svc","hosts":[{"ip":"10.53.1.2","port":9002,"weight":1.0,
 "healthy":true,...}],"reachProtectionThreshold":true,"valid":true}
```

源码对照(**源码确认**,解释上表):`ServiceUtil.selectInstancesWithHealthyProtection`(2.5.5 `naming/.../utils/ServiceUtil.java:185-232`)的过滤器开头是 `if (serviceMetadata == null) { return; }`;而 `updateServiceMetadata` 只有显式的服务 CRUD(`ServiceOperatorV2Impl`)会调。**纯实例注册的服务没有 ServiceMetadata,保护阈值逻辑整个跳过**。`metadataManager.getServiceMetadata(service).orElse(null)`(InstanceOperatorClientImpl.listInstance:197)。

结论:

- 「实例全部不健康时 Nacos 返回全部标成健康」(**实测确认,但仅在服务元数据存在的服务上成立**)。
- 生产上绝大多数微服务是 SDK/OpenAPI 注册实例、从不显式建服务对象 → **没有元数据 → 全部不健康时就原样返回 healthy=false**(实测确认;源码推断解释了机制)。
- 3.x 的 v3 client 返回是平铺数组,**没有 `reachProtectionThreshold` 字段**,客户端无法感知保护是否触发(实测确认;v2 推送结构有没有此字段本轮未验证)。

### 对设计的影响(第 8 节「保护阈值」要改,由 owner 汇总)

- design.md 第 8 节现在写「实例全部不健康时,组件拉到的是『全部健康』,target 不会被摘」——这只对**显式建过服务对象**的服务成立。对纯实例注册的微服务,全部不健康时组件拉到的期望就是**空**。
- 也就是说「全部不健康 → 摘光 target」在默认场景(无元数据)下**会**发生(受 `empty_grace_sec` 保护),而不是设计假设的「不会发生」。`empty_grace_sec` 的复查+宽限期机制因此更重要;「第一批不做『全部不健康就摘光』」这个非目标条款和第 8 节保护阈值一节需要按此改写。
- 3.x 无法从 v3 client 响应区分「真健康」和「保护阈值翻出来的健康」,过滤逻辑只能照抄 2.x 语义,别依赖该标志。

## 3.3.1 的 v3 client 列表与 enabled 过滤(回应 task 指定的专项)

结论与 docs/verified-facts.md 第 2.2 节相反:**实测确认 v3 client list 不返回 enabled=false 的实例**,与源码结论(InstanceOpenApiController/InstanceOperatorClientImpl 的 enableOnly=true、ServiceUtil checkEnabled)一致。verified-facts.md 2.2「返回全部实例(含 enabled=false 的)」需要订正(由 owner 统一改,本 worker 不动该文件)。

复现:`.3:8003` 注册时 `enabled=false healthy=true`,`ephemeral=false`;在「无元数据」和「有元数据 + protectThreshold=0.99」两种服务下,v3 list 都不返回它;同一服务里 enabled=true 的实例都正常返回。

## 版本探测(补充清单第 3 条的两步探测,本轮覆盖一半)

| 探测动作 | 2.5.5 | 3.3.1 |
| --- | --- | --- |
| `GET /nacos/v3/client/ns/instance/list`(不带鉴权) | 404 | 403(路径存在,鉴权挡住) |
| `GET /nacos/v3/admin/core/state` | 404 | 200 |
| gRPC 端口(8848+1000)TCP 连接 | 通(39848) | 通(29848) |

- 「v3 client 接口 404 → 1.x/2.x,非 404(403/200)→ 3.x」**实测确认**(两步探测的第一步成立;403 也算 3.x,比「非 404 即 3.x」更准确)。
- 第二步(gRPC 端口区分 1.x/2.x):2.x 端口通已确认;**1.x 端口不通仍未验证**(1.4.6 不在本轮,由另一 worker 覆盖)。

## 附带发现(对 E2E 测试和设计都有影响)

1. **OpenAPI 注册、无心跳的实例会被服务端翻成 unhealthy**(**实测确认**,机制未深究——源码推断是 IpPortBasedClient 过期后实例健康重算):`ephemeral=false healthy=true` 注册后首次列表 `healthy=true`,数分钟后同一实例变 `healthy=false`(2.5.5 与 3.3.1 都观察到)。→ 后续 E2E 用 OpenAPI 注册实例时,要么带心跳,要么注册后立即断言;不要假设它长期健康。
2. **服务一旦注册过 permanent 实例,就固定为 persistent 服务**,再注册 ephemeral 实例被拒(**实测确认**):`{"code":30000,"data":"errCode: 400, errMsg: Current service DEFAULT_GROUP@@probe-unhealthy-svc is persistent service, can't register ephemeral instance.","message":"server error"}`。
3. 3.3.1 的 **v3 admin 接口也只收表单参数**,JSON body 报 `{"code":10000,"data":"Required parameter 'serviceName' type String is not present","message":"parameter missing"}`(实测确认)。写 Kong 探针时同理:先试表单。
4. 2.5.5 和 3.3.1 的新容器都要先做管理员初始化(见上),`/v1/auth/users/admin`(2.5.5)或 `/v3/auth/user/admin`(3.3.1)。组件 F2「用一次真实查询验凭据」时,对未初始化的服务端会把「账号不存在」返回为 401/403,报 422 即可,无需区分。

## 结论标注汇总

| 结论 | 标注 |
| --- | --- |
| 1.x/2.x 用 `/v1/ns/instance/list`,3.2+ 只有 `/v3/client/ns/instance/list`,v1 路由在 3.3.1 返回 501 | 实测确认 |
| v3 client 接口在主端口 8848 | 实测确认 |
| serviceName 分组:1.x/2.x 用 `分组@@服务名`(或 groupName 参数),3.x 只用 groupName 参数 | 实测确认 |
| namespaceId=public 显式传等效 | 实测确认 |
| token 放 query 或 header 等效;无 token / 假 token 都是 HTTP 403 | 实测确认 |
| enabled=false 实例在 v1 list 和 v3 client list 都不返回(verified-facts 2.2 相反,需订正) | 实测确认 |
| 服务不存在返回 200 + 空 hosts / 空 data | 实测确认 |
| 保护阈值只在服务元数据存在时生效;纯实例注册的服务全部不健康时原样返回 healthy=false | 实测确认 + 源码确认 |
| 3.x v3 client 响应无 reachProtectionThreshold 标志 | 实测确认 |
| OpenAPI 注册的无心跳实例会被翻 unhealthy | 实测确认(机制为源码推断) |
| token 过期行为、1.x gRPC 端口、2.x 推送结构里的保护阈值标志 | 仍未验证(不在本轮范围) |
