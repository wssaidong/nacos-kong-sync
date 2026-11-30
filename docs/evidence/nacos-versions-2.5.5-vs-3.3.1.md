# 实测证据:Nacos 各版本的实例接口(2.5.5 与 3.3.1)

- 时间:2026-11-30
- 测的人:Bug 调查
- 环境:一次性容器 `nacos/nacos-server:v2.5.5` 与 `nacos/nacos-server:v3.3.1`,各起一个 standalone 实例,随机端口映射到 127.0.0.1,挨个打接口
- 清理:测完容器已删除
- 标注:下面各表都是**实测确认**。2.5.5 这一列是关着鉴权测的;3.3.1 是默认配置(鉴权开着、还没建账号)

## 路径与返回

| 路径 | Nacos 2.5.5 | Nacos 3.3.1 |
| --- | --- | --- |
| `/nacos/v1/ns/instance/list` | **200**,老格式 `{name:"DEFAULT_GROUP@@probe", groupName, clusters, cacheMillis:10000, hosts:[{ip,port,healthy,enabled,weight}], lastRefTime, checksum}` | **501 Not Implemented**(接口已删) |
| `/nacos/v2/ns/instance/list` | **200**,`{code:0, message:"success", data:{...}}` | **404 Not Found** |
| `/nacos/v3/client/ns/instance/list` | **404** | 路径存在;无 token → **403** `{code:10001, message:"access denied"}` |
| `/nacos/v1/ns/service/list` | 200 `{count:0, doms:[]}` | **501** |
| `/nacos/v2/ns/service/list` | 200 `{code,message,data:{count,services:[]}}` | **404** |
| `/nacos/v3/client/ns/service/list` | **404** | **501**(3.x 的服务列表不在这个路径) |
| `/nacos/v1/auth/users/login`、`/nacos/v1/auth/login` | 路由在(关鉴权时 500「User nacos not found」) | 路由在(403「User not found」) |
| `/nacos/v3/auth/user/login` | **404** | 路由在(403) |

## 增删查(2.5.5,v1 路径)

```
POST   /nacos/v1/ns/instance?serviceName=demo&ip=10.0.0.9&port=8080  → 200 "ok"
GET    /nacos/v1/ns/instance/list?serviceName=demo                     → 200 hosts:[{ip:"10.0.0.9",port:8080,healthy:true,enabled:true,weight:1.0}]
DELETE /nacos/v1/ns/instance?serviceName=demo&ip=10.0.0.9&port=8080  → 200 "ok"
GET    ...?serviceName=does-not-exist                                 → 200 hosts:[](不是 404)
```

## 三条对设计有影响的结论

1. **版本 → 路径的映射按实测写死**:1.x/2.x 走 v1(或 2.x 的 v2 信封),3.x 只能用 `/nacos/v3/client/ns/instance/list`;3.x 上 v1 是 501、v2 是 404,这两个就是版本特征码,可以用来做自动探测。
2. **3.x 默认开鉴权**:3.3.1 的 `application.properties` 里 `nacos.core.auth.enabled=true` / `admin.enabled=true` / `console.enabled=true` 都是没注释掉的默认值;容器**必须**设 `NACOS_AUTH_TOKEN`(base64),不设启动脚本直接 exit 255;而且 3.x 的 schema 里没有默认用户(`grep "insert into users" conf/*.sql` 没有),得先建账号,否则组件拿到的是 403。
3. **「服务不存在」和「服务没有实例」在 HTTP 层分不出来**:2.x 对不存在的服务返回 200 + `hosts: []`。所以空实例只能靠二次确认(等 5 秒再拉 + grace 期)判断,不能靠状态码。

## 对设计第 9 节的补充

| 设计里的待实测项 | 实测结论 |
| --- | --- |
| 「3.x 的 v3 client 接口在不在主端口上」 | 在。`/nacos/v3/client/ns/instance/list` 走主端口(8848),无 token 返回 403 |
| 「1.x、2.x 的 `serviceName` 写法」 | 2.5.5 上传 `serviceName=demo&groupName=DEFAULT_GROUP` 可用,返回的 `name` 是 `DEFAULT_GROUP@@demo` 形式。1.x 未测 |
| 「登录接口按版本」 | 3.3.1 上 `/nacos/v3/auth/user/login` 和 `/nacos/v1/auth/users/login` 路由都在;2.5.5 上只有 v1 两个别名。3.x 客户端先试 v3、404/501 再退 v1 的逻辑成立 |
| 「探测:请求一次 v3 client 接口,返回 404 就是 1.x 或 2.x」 | 要改成认 **403**:3.x 在没有 token 时返回的是 403 而不是 200。完整探测顺序:试 v3 client → 200/403 = 3.x;404 → 试 v2 → 200 = 2.x;404 → 按 1.x 走 v1 |
| 「3.x 的这条接口按源码注释不返回 `enabled=false` 的实例」 | 本轮没测,这一行不构成依据;以 `docs/verified-facts.md` 2.2 和阶段一的实测记录为准 |

## 两个环境事实

- Nacos 2.5.5 启动约 28s、3.3.1 约 62s 才应答第一个 HTTP 请求。探测逻辑要留够超时。
- 3.x 控制台在 8080 独立端口,`/nacos/v1/console/health/readiness` 在 8848 上是 404。

## 没测到的

- **Nacos 1.x**:本机拉不到 1.x 镜像(Docker Hub 直连超时,配置的镜像加速器里没有 1.4.8 标签),v1 的路径按 2.5.5 实测的走,留到实测阶段补。
- 3.x 的服务列表接口路径(通配订阅才需要,第一批是按服务名精确订阅)。
- `nacos-client` 3.3.x 连 2.x / 3.x 服务端的推送回调行为与断线恢复。
