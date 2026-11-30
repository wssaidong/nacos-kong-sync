# 阶段一实测进度(暂停中)

> **按 owner 要求暂停:2026-11-30 09:35 起,本地全部 `nks-` 开头容器已停(只停未删),等通知再继续。**
> 恢复时从下文「各容器重建命令」与「续作顺序」接着做;本文件最后更新于暂停时刻。

## 总体状态

| 实测项 | 状态 | 产物 / 结论 |
| --- | --- | --- |
| 1 Java 客户端生命周期(2.5.5/3.3.1,开鉴权) | 做了一半 | 2.5.5 冒烟通过(raw/01-smoke-2a.txt);3.3.1 未跑;token 60s 过期恢复、容器重启重订阅、错误密码,均未跑 |
| 2 十个 (注册中心, namespace) 客户端的线程/内存/连接 | 未开始 | 探针代码就绪(ResourceProbe),需起容器后跑 |
| 3 同客户端双服务退订后另一个是否照常推送 | 未开始 | NamingProbe `unsub` 已实现 |
| 4 实例列表 HTTP API 矩阵(3 版本 × 鉴权) | 未开始 | HttpApiProbe 就绪;工程骨架分支 `probes/s-01-nacos-instance-list.md` 已覆盖部分结论(见下) |
| 5 Nacos 重启后实例列表空窗时长(定 empty_grace_sec) | 未开始 | 计划:docker restart 2a/3a 秒表实测 |
| 6 版本探测(v1/v2/v3 端点、gRPC 客户端对 1.4.6) | 未开始 | HttpApiProbe `state` 子命令就绪;协调者加测 v2 列表状态码的要求在案 |
| 7 Kong target 行为(3.0.1 + 3.9.2) | **完成** | raw/07-kong-301.txt、raw/07-kong-392.txt(记录 .md 未写) |
| 8 SQLite(WAL/kill -9/迁移) | **完成** | 08-sqlite.md + raw/08-sqlite.txt |
| 9 标签选择器服务 HTTP 拉取范围(协调者加测) | 未开始 | 若服务端无标签配置则如实记「仍未验证」 |

## 已确认的实测结论(按项)

### 项 7:Kong target(双版本,DB-backed,均完成;结论以 raw 输出为准)

条件:两版本镜像均为 amd64,本机 OrbStack 用 Rosetta 仿真跑;当时机器负载高;每条路径只跑一次,数字只能看相对关系。`balancer not found` 的次数是当时运行时看日志记下的,暂停后无法复核。

- 3.0.1 DB-less 模式直接拒绝 Admin API 实体写(error code 12, operation unsupported)→ 探针全部改 DB-backed(postgres:16-alpine)。
- A 组(upstream 建完隔 3 秒再写 target):3.0.1(admin 18001 / proxy 18008)首次流量 3305ms 后、全部 ok 3578ms;3.9.2(admin 18002 / proxy 18009)1050ms。
- B 组(upstream 建完立刻写 target):两版都是马上生效,3.0.1 171ms / 3.9.2 111ms。
- LATENCY-F(全部权重摘 0 后 POST 新 target `[::1]:8001`):3.0.1 那次 15s 内未接流量,原因未定;有一个没排除的普通原因——该 target 是 IPv6 回环地址,未验证过 3.0.1 容器内 `[::1]:8001` 是否可连;3.9.2 是 1177ms。
- PATCH 权重 0/1 生效:3.0.1 132/146ms,3.9.2 约 106-118ms;DELETE 204 → 同地址重 POST 201:3.0.1 恢复 429ms,3.9.2 319ms;IPv6 `[::1]:8001` 被归一化为 `[0000:...:0001]:8001`,按原串 GET 404、按 id PATCH/DELETE 正常。
- 运行时日志见 `balancer not found`(3.0.1 ×32,3.9.2 ×18)。
- 观测小结:Admin API 返回 201 不代表数据面已就绪,写入→生效延迟波动大(A 组 1-3.6 秒,B 组约 0.1-0.2 秒,各只跑一次)。此前「upstream 创建竞态导致 target 掉出 balancer / 首批 target 可能永远进不了 balancer / 必须等待重试」的说法**没有数据支撑**(被设计成复现竞态的 B 组反而是立刻生效的),已收回;对设计的影响待对照测试(见续作顺序)后重写。
- target 对象没有独立 port 字段,按 `target` 字符串匹配;重复 POST 同地址 409(UNIQUE)。

### 项 8:SQLite(完成)

- WAL 1 写 + 2 读并发 5s:写 14 万行、读 818 次,0 次 BUSY → 读写不互斥。
- kill -9 写入进程:已提交批次(3 批 30 行)完整可读、无撕裂 → 事务边界可靠。
- 迁移脚本连跑两遍无错;裸 `ALTER ADD COLUMN` 重复执行会报错 → 迁移器必须先查 `PRAGMA table_info` 列存在。

### 项 1:Java 客户端(只完成冒烟部分,2.5.5 + 鉴权)

- `serverAddr` 写 `localhost` 时 NamingService 创建要 23-38s(IPv6 `::1` 连接竞争;当时观察,原始输出没留存,恢复后补跑并留存);写 `127.0.0.1` 只要 2-4s → 设计/文档必须强制 `127.0.0.1` 或显式 IP。
- 订阅生效快:注册后 ~530ms 收到 NamingEvent;回调跑在 `nacos.publisher-...InstancesChangeEvent` 共享线程上 → 回调里不能做慢活,设计需把「收事件」和「写 Kong」分线程。
- 注册/注销/事件载荷字段(ip:port w= healthy= enabled=)符合预期(raw/01-smoke-2a.txt)。

### 工程骨架分支已有的 s-01 结论(只读引用,本项目未重跑)

s-01 在工程骨架分支上(本地,未推送)`probes/s-01-nacos-instance-list.md` 已测:3.3.1 上 v1 列表接口返回 501;v3 client 接口在 8848;登录/写接口只收 form 参数(JSON 报 400);无 token/假 token 均报 403;列表不返回 `enabled=false` 实例(v1/v3 一致,verified-facts §2.2 已在主干修正);服务不存在返回 200 + 空列表;永久实例与临时实例混用报 code 30000;保护阈值只在显式建过的服务上生效。恢复后项 4/6 直接引用并补我自己的 raw 输出。

## 各容器重建命令(暂停时全部只停未删,`docker start` 即可;密码/Token 一律占位)

```bash
# 网络(已存在则跳过): docker network create nks-net

# --- Nacos 2.5.5 无鉴权 (nks-nacos2n) ---
docker run -d --name nks-nacos2n --network nks-net -e MODE=standalone \
  -e JVM_XMS=256m -e JVM_XMX=512m \
  -p 18858:8848 -p 19858:9848 -p 19859:9849 nacos/nacos-server:v2.5.5

# --- Nacos 2.5.5 鉴权 + token 60s (nks-nacos2a) ---
docker run -d --name nks-nacos2a --network nks-net -e MODE=standalone \
  -e NACOS_AUTH_ENABLE=true -e NACOS_AUTH_TOKEN=<base64随机串> \
  -e NACOS_AUTH_IDENTITY_KEY=<identity键> -e NACOS_AUTH_IDENTITY_VALUE=<identity值> \
  -e NACOS_AUTH_TOKEN_EXPIRE_SECONDS=60 -e JVM_XMS=256m -e JVM_XMX=512m \
  -p 18848:8848 -p 19848:9848 -p 19849:9849 nacos/nacos-server:v2.5.5
# 建管理员(无默认账号): curl -X POST http://127.0.0.1:18848/nacos/v1/auth/users/admin \
#   -d 'username=<本地探针临时账号>&password=<占位>'
# 权限必须是全局 admin:普通「admin 角色」不够;API 也拒绝直接建 ROLE_ADMIN —— 只能走上面的 admin-init。

# --- Nacos 3.3.1 无鉴权 (nks-nacos3n) / 鉴权 (nks-nacos3a) ---
# 3.3.1 镜像启动脚本强制要求 NACOS_AUTH_TOKEN/IDENTITY_KEY/IDENTITY_VALUE,关鉴权也要给占位值。
docker run -d --name nks-nacos3n --network nks-net -e MODE=standalone \
  -e NACOS_AUTH_TOKEN=<base64随机串> -e NACOS_AUTH_IDENTITY_KEY=<k> -e NACOS_AUTH_IDENTITY_VALUE=<v> \
  -e JVM_XMS=256m -e JVM_XMX=512m \
  -p 18868:8848 -p 19868:9848 -p 19869:9849 nacos/nacos-server:v3.3.1
docker volume create nks3a-data
docker run -d --name nks-nacos3a --network nks-net -e MODE=standalone \
  -e NACOS_AUTH_ENABLE=true -e NACOS_AUTH_TOKEN=<base64随机串> \
  -e NACOS_AUTH_IDENTITY_KEY=<k> -e NACOS_AUTH_IDENTITY_VALUE=<v> \
  -e JVM_XMS=256m -e JVM_XMX=512m -v nks3a-data:/home/nacos/data \
  -p 18878:8848 -p 19878:9848 -p 19879:9849 nacos/nacos-server:v3.3.1
# 3.x admin-init: curl -X POST http://127.0.0.1:18878/nacos/v3/auth/user/admin -d 'username=<本地探针临时账号>&password=<占位>'
# 注意 3.x:8848 上还有 v3 client API;console 在另一端口;v1/v2 实例控制器已移除(预期 404/501)。

# --- Nacos 1.4.6 无鉴权 (nks-nacos14, amd64 镜像 Rosetta 跑) ---
docker run -d --name nks-nacos14 --network nks-net -e MODE=standalone \
  -p 18888:8848 nacos/nacos-server:v1.4.6

# --- Kong 3.0.1 / 3.9.2(DB-backed,dbless 拒绝 Admin API 写)---
docker run -d --name nks-pg301 --network nks-net \
  -e POSTGRES_USER=kong -e POSTGRES_DB=kong -e POSTGRES_PASSWORD=<pg密码> postgres:16-alpine
docker run --rm --network nks-net -e KONG_DATABASE=postgres \
  -e KONG_PG_HOST=nks-pg301 -e KONG_PG_USER=kong -e KONG_PG_PASSWORD=<pg密码> \
  kong:3.0.1-ubuntu kong migrations bootstrap
docker run -d --name nks-kong301 --network nks-net \
  -e KONG_DATABASE=postgres -e KONG_PG_HOST=nks-pg301 -e KONG_PG_USER=kong -e KONG_PG_PASSWORD=<pg密码> \
  -p 18001:8001 -p 18008:8000 kong:3.0.1-ubuntu
# 3.9.2 同理:nks-pg392 / nks-kong392,-p 18002:8001 -p 18009:8000,镜像 kong:3.9.2-ubuntu;
# migrations bootstrap 必须在没有并发 kong 进程写同一库时执行。

# 编译/运行探针(独立 Maven 模块,仓库根没有 pom):
#   mvn -f probes/pom.xml -q compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt
#   mvn -f probes/pom.xml -q -Pclient25 compile dependency:build-classpath -Dmdep.outputFile=target/cp25.txt
#   java -cp "probes/target/classes:$(cat probes/target/cp.txt)" nks.probes.<Main> ...
```

## 已踩过的坑(恢复前先读)

1. 本机负载 >15 时 3.x 容器 Derby 报 `Login timeout exceeded` 直接 Exit(1) → 错峰启动、加大堆、失败就重试。
2. Derby 崩溃恢复可能撕裂:出现「admin-init 报 have admin user + 登录报 user not found」时直接重建容器,别修。
3. 3.3.1 无鉴权也要给三个 auth 环境变量(启动脚本强检)。
4. `localhost` 当 serverAddr 极慢(IPv6 竞争;当时观察,原始输出没留存,恢复后补跑并留存),探针一律 `127.0.0.1`。
5. `docker restart` kong 容器会留 stale `worker_events.sock` 起不来 → 用全新 `docker run`,不要 restart。
6. 拉镜像需第三方 mirror + `--platform linux/amd64`(nacos 1.4.6、kong 均无 arm64;OrbStack Rosetta 仿真)。
7. Kong target 按 `target` 字符串匹配(无 port 字段);IPv6 会归一化,按原串查 404。
8. 记录里不写:真实账号/密码/Token、`/Users/...` 绝对路径、带本机账号名的分支名、mirror 域名。

## 续作顺序(恢复时)

1. `docker start` 九个容器,等健康(负载高时启动可能要几分钟);2a/3a 若 Derby 撕裂按坑 2 重建。
2. 项 1:`NamingProbe` 跑 2a(含 token 60s 过期恢复、错误密码)、3a;项 5 用 `docker restart` 秒表实测空窗。
3. 项 2/3:`ResourceProbe` 10 对 (server,ns) + `lsof` 连接数;`unsub` 对照。
4. 项 4/6/9:HttpApiProbe 矩阵 + v2 列表状态码(2.5.5 带/不带 token;3.3.1;1.4.6 预期 404)+ `state` + gRPC 客户端对 1.4.6 的报错与耗时;标签选择器三项对照。
5. 交叉核对 `nks-measured-evidence` 分支(4972896)上 `docs/evidence/` 的两份记录(Kong 数据面、Nacos 版本差异),数字差异写明。
6. Kong 对照测试(重写项 7 结论前必做):(a) A、B 两条路径每版各重复 10 次,记每次首次流量时间;(b) F 组换 `127.0.0.1:8001` 做一次对照,并单独验证容器内 `[::1]:8001` 是否可连;(c) 记 nginx worker 数;(d) 失败请求按状态码和 error.log 行分类计数。
7. 补写记录文件:01…07、09(08 已写);全部按脱敏规则。
8. 收尾清理:删全部临时容器/网络/卷/mirror 镜像,验证两个 Kong 无残留 `nks-probe*` upstream;提交;是否推送听协调者(owner 说先不推)。
