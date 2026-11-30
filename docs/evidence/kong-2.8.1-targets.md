# 实测证据:Kong 2.8.1 的 target 行为

- 时间:2026-11-30
- 测的人:Bug 调查
- 环境:一次性容器,Kong 2.8.1(官方 `kong:2.8.1-ubuntu`,arm64 原生)+ Postgres 13.23,DB 模式,单节点、8 个 worker,两个 `hashicorp/http-echo` 后端 A/B(Kong 代理端口发请求,靠响应里的 `AAAA` 判断落到哪里),Admin API 走本机回环端口
- 清理:测完容器已 `docker stop`(owner 要求先停 Docker),随后删除
- 标注:**实测确认**=本机跑出来的;**源码确认**=读 2.8.1 镜像自带的源码(不是推断);**仍未验证**=没测

## 为什么要测

设计第 10 节关于 Kong 2.x 有三条说法,当时只有源码推断:「记录是追加式的,一条条累加」「删掉最新一条后,更早的记录会重新生效」「同一地址再 POST 是原地更新,不返回 409」。第一条和第二条正是「下线用权重 0、不用 DELETE」的依据,也是 2.x 被放到第二批的部分理由。这三条在 2.8.1 上逐条验了一遍。

## 结论:三条里两条不成立

| 设计里的说法 | 2.8.1 实测 | 依据 |
| --- | --- | --- |
| 同一地址再 POST 是原地更新,不返回 409 | **成立** | POST 已存在的地址返回 **200**,`id` 不变、`created_at` 不变;新地址才 201 |
| 记录是追加式的,一条条累加 | **不成立** | 一个地址只有**一条**记录:Postgres 里一行,列表和 `/targets/all` 都只返回这一条 |
| 删掉最新一条后,更早的记录会重新生效 | **不成立** | `DELETE` 是物理删除(204),再删 404;删掉之后列表里没有任何旧记录回来(下面 E 段有逐步记录) |

也就是说,**2.x 上不存在「target 历史记录」,`DELETE` 在 2.8.1 上是安全的**。第 10 节「2.x 下线要用权重 0」的理由不成立。

源码对得上:`kong/api/routes/upstreams.lua` 的 POST 处理先调 `update_existent_target`,命中就 `kong.response.exit(200, entity, { ["Deprecation"] = "true" })` 并注释说明「用 POST 更新 target 是为兼容保留的,下个大版本废弃」,没命中才走创建;`kong/db/dao/targets.lua` 的 `insert` 对已存在的 (upstream, address) 返回唯一约束冲突,没有第二行存在的地方。

## 数据面(E 段):2.8.1 的生效比 3.0.1 慢,原因是 worker 事件靠 1 秒轮询

**单次测量,而且当时宿主机负载很高,只能当量级参考。** 每一轮在前面持续打 80 req/s 的探针,记录 Admin API 返回之后还有多少个请求打到旧状态。

| 操作 | Admin 返回后 | 对照 Kong 3.0.1 |
| --- | --- | --- |
| 给空 upstream 加第一个 target | 55–100ms 后开始有 200;残留 503 到约 0.73–0.93s | 36–52ms 开始接流量 |
| `PATCH weight=0`(唯一 target) | 还有 16 个请求打到 200,之后全 503 | 立刻停,一个都没中 |
| `PATCH weight=100`(从 0 恢复) | 181ms 后开始有 200;503 残留到约 0.87s | 154ms 恢复 |
| `DELETE`(weight>0 的唯一 target) | 还有 17 个请求打到 200,之后全 503 | 立刻停,一个都没中 |
| target 全部删掉之后 | 503 `failure to get a peer from the ring-balancer`(与 3.0.1 一致) | 同 |

**源码确认的原因**:2.8.1 的 worker 事件是 `resty.worker.events`(`kong/global.lua` 里 `interval = 1`,秒),写操作只在**处理这次 Admin 请求的那个 worker** 里当场生效,别的 worker 靠 1 秒一次的共享内存轮询才拿到(`resty/worker/events.lua` 用 `ngx.timer.at(_interval, do_timer)` 轮询)。Kong 3.0.1 默认换成了 unix socket 的 broker(`resty.events.compat`,`worker_events.sock`;只有开了 `legacy_worker_events` 才回到 1 秒轮询),所以 3.x 上「写完立刻生效」。

含义:**「Admin API 返回成功」不等于「数据面已经按新状态走」**。3.x 上这个差可以忽略(实测 < 52ms);2.x 上最多约 1 秒,按 worker 个数分几批。

## 管理面其余实测结果

| 项 | 实测结果 |
| --- | --- |
| POST 已存在地址时字段语义 | 传了的字段替换、没传的保持:`tags=['other']` 把原 tags 换掉;不传 tags 保留;`tags=[]` 清空 |
| `PATCH` 按 `id` 或按地址 | 都 200;只传 `weight` 时 `tags` 保留 |
| 权重 | 0–65535(`65536` / `-1` → 400 `value should be between 0 and 65535`);不传默认 100;建的时候就给 0 可以 |
| 地址规范化 | 不带端口补 `:8000`(`203.0.113.1` → `203.0.113.1:8000`);端口越界 400;IPv6 存成补零的 `[0000:…:0001]:8080`,按原始串改删 404,按 `id` 或补零串可以 |
| upstream 名 | 必须是合法主机名:`a:b`、`a@@b`、`a/b`、带空格都 400 `must be a valid hostname`;300、301 字符可以;设计里 `nacos.<注册中心>.<namespace>.<服务名>` 这种形状(实测用 `nacos.reg-a.ns_b.Svc`)201 |
| 重名 upstream | 409 `UNIQUE violation detected on '{name="…"}'`(code 5) |
| tag | `a:b`、`a@@b`、200 字符可以;含 `,`、`/`、空格或空串 → 400;`PATCH` upstream 是整体替换 tags |
| 未知 upstream 上 POST target | **500** `{"message": "An unexpected error occurred"}`(不是 404);GET/DELETE 目标列表才是 404 |
| Content-Type | JSON body 不带 `Content-Type` → 400(被当成表单解析);表单编码 + 头 → 201;GET/DELETE 带 JSON 头、没 body → 200/204 正常 |
| 分页 | 默认每页 100;`size` 超过 1000 被静默截到 1000;`size=0`/`-1` → 0 行;`size=abc` → 400;`next` 是相对路径、带**数字 offset**(`/upstreams/{u}/targets?offset=100`),和 Host 头无关;约 1002 条时默认翻 11 页、`size=1000` 翻 2 页(1000 + 2);`/targets/all` 同样分页;全局 `GET /targets` → 404 |
| 列表顺序 | `GET /upstreams/{u}/targets` 新的在前(`created_at` 倒序);`/targets/all` 旧的在前 |
| offset 分页的一致性 | **边翻边写会漏行**:翻完第 1 页后删一行、加一行,新增的那条(排第一)两页都翻不到,漏 1 行。源码:`page_for_upstream` 每次从 DB 读出这个 upstream 的**全部** target 再在内存里按 offset 切片 |
| 无路由 / 后端不可达 | 无路由 404 `no Route matched with those values`;后端端口没人听 502 `An invalid response was received from the upstream server`;target 全没了 503 |
| 错误日志 | 这次测试只在日志里看到自己测出来的两类:后端端口不通的 `connect() failed (111: Connection refused)`,和一个不存在的域名出来的 `queryDns()` 警告;没有别的报错 |

## 对设计的影响

1. **第 10 节的 2.x 结论要按实测改**(具体句子见下一节)。「2.x 用权重 0」不是必须的了,2.x 上 `DELETE` 和 3.x 一样干净。
2. **「第一批只支持 Kong 3.x」这个决定本身不用动**(owner 2026-11-30 定),但要清楚它现在是范围决定,不再是「2.x 上没办法安全下线」。如果当初排 2.x 就是因为上面那两条,可以重新考虑;真正要补的差异是下面这几条。
3. 如果以后接 2.x,同步器要多认几种返回:**POST 已存在返回 200**(不是 409,要当「已存在」处理)、**翻页的 `next` 是数字 offset**、**未知 upstream 上 POST target 返回 500**。
4. **「分页拉全再比对」在 2.x 上不严密**:边翻边写会漏行,漏掉的行会被当成「实例没了」而删掉。要做 2.x 就得一次拿满(`size=1000`,必要时分批按地址前缀)或者对「要删的」做二次确认。
5. **数据面生效延迟按版本不同**:3.x 基本立刻(< 52ms),2.x 最多约 1 秒。端到端矩阵里「记 Nacos 变化到 Kong targets 跟上」的阈值不能混用。

## 建议改写这几句(都在 `docs/design.md`,main 上 `4b96582` 那版)

第 10 节第 1 条:

> 原文:Kong 2.x 是追加式的:记录一条条累加,查列表返回每个地址最新的一条;删掉最新一条,更早的记录会重新生效。所以第一批的写法只适用于 3.x,2.x 的接入放第二批(下线要用权重 0)。
>
> 建议:Kong 2.8.1 上一个地址只有一条记录,同一地址再 POST 是原地更新(200,不是 409),`DELETE` 是物理删除、删掉之后没有更早的记录生效(实测,见 `docs/evidence/kong-2.8.1-targets.md`)。所以 2.x 不是追加式,`DELETE` 在 2.x 上也能用。第一批只支持 3.x 是范围决定(owner 2026-11-30 定),不是 2.x 下不了线。

第 10 节第 3 条末尾:

> 原文:原来选权重 0 只是为了兼容 Kong 2.x。
>
> 建议:原来选权重 0 是照 2.8.1 源码推断「2.x 上 DELETE 会让更早的记录重新生效」;这条在 2.8.1 上实测不成立,保留 `DELETE` 是因为不留权重 0 的记录,不是因为 2.x。

第 17 节「线上有 Kong 2.x 的集群」那行:

> 原文:…在 2.x 上用 DELETE 会让更早的记录重新生效,所以不做「能用但不保证」。2.x 支持放第二批
>
> 建议:…2.x 放第二批是范围决定。2.x 接入前要补:POST 已存在返回 200、翻页是数字 offset 且边翻边写会漏行、未知 upstream 上 POST target 返回 500;2.2 以前的版本没测。

第 18 节:

> 原文:支持 Kong 2.x:下线改用权重 0(2.x 上 DELETE 会让更早的记录重新生效),并清理只增不减的 target 历史记录。
>
> 建议:支持 Kong 2.x:POST 已存在返回 200 要当已存在处理;翻页的 `next` 是数字 offset,边翻边写会漏行,要一次拿满;未知 upstream 上 POST target 返回 500;数据面生效最多约 1 秒(worker 事件 1 秒轮询)。2.2 以前的版本没测。

第 19 节证据表:「2.x 上 DELETE 后旧记录重新生效」原来列在「只是推断,没测过」,2.8.1 测过了而且不成立,应挪到「实测确认」并改说法。

`docs/verified-facts.md` 第 55 行「2.x 的 target 记录只增不减」:2.8.1 实测不成立,一个地址只有一条记录,`DELETE` 会删掉。

`docs/design-full-2026-11-30.md` 里 9.4、9.5 两张表和末尾「待验证」里的同类说法,是留档的早期版本,可以只在前言注明以 `docs/evidence/kong-2.8.1-targets.md` 为准。

## 怎么复现

1. 起 Kong 2.8.1(DB 模式)+ Postgres,`kong migrations bootstrap`,再起两个 `hashicorp/http-echo`(注意它监听 **5678** 端口,不是 8080)。
2. 建 upstream、service、route,代理端口发 `curl` 确认 503(还没有 target)。
3. 用脚本以约 80 req/s 持续打代理端口,中间执行一次 Admin 操作,记录每个请求的开始/结束时刻和响应,按「Admin 返回的时刻」把请求分成之前/之间/之后三组;时间都相对 Admin 返回时刻算。
4. 管理面用例覆盖:重复 POST、PATCH(按 id / 按地址)、DELETE、权重边界、地址规范化、名与 tag 的字符规则、未知 upstream、分页(`size` 边界、`next`、顺序、边翻边写的漏行)、Content-Type。

测量脚本是一次性的、硬编码了容器名,没有进仓库;要重测说一声,按上面四步重写一遍即可。

## 没测到的

- **Kong 2.0–2.7**:源码里「用 POST 更新 target」的注释说这是兼容 **2.2.0 以前**的写法,暗示更早版本的行为和 2.8.1 不同,没验。所以上面的结论只能写「2.8.1 上成立」。
- Kong 1.x、Kong 的 DB-less(声明式)模式。
- 多节点(几个 Kong 节点共用一个 DB):`cluster_events` 跨节点传播的延迟没测。
- 响应头 `Deprecation: true`:只在源码里看到,那次测量没有抓响应头。
- 严格的「优雅摘流」测量:上面的数据面数字是单次、宿主机高负载下的,只能看量级;要精确值需要单独的、低负载的重复测量。
