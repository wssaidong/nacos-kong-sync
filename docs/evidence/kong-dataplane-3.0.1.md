# 实测证据:Kong 数据面行为(Kong 3.0.1)

- 时间:2026-11-30
- 测的人:Bug 调查
- 环境:一次性容器(Kong 3.0.1 + Postgres + 两个 `hashicorp/http-echo` 后端 A/B),走 Kong 代理端口发请求,靠响应里的 `AAAA` / `CCCC` 判断落到哪个后端
- 清理:测完容器和网络已全部删除
- 标注:下面各表都是**实测确认**;「对设计的影响」是从实测推出来的结论

## 数据面实测结果

| 场景 | 实测结果 |
| --- | --- |
| 新增 target 后多久开始接流量 | **36–52ms**(1–2 个请求就打到) |
| `PATCH weight=0` | **立刻不再接流量**:150 个请求 / 1.9s,一次都没中;没有优雅摘流 |
| `weight` 从 0 改回 100 | 154ms 后恢复接流量 |
| `DELETE` target | **立刻不再接流量**:150 个请求 / 1.8s,一次都没中;没有优雅摘流 |
| upstream 下一个 target 都没有 | 数据面 **503** `failure to get a peer from the ring-balancer` |
| 新建 route 后立刻请求 | 偶发 **404** `no Route matched`(路由器缓存重建有延迟),稍后恢复 |

## 同一轮测到的管理面规则

| 项 | 实测结果 |
| --- | --- |
| target 权重取值 | 0–65535,传 65536 返回 400 `schema violation` |
| upstream 名 | `.` `_` `-`、大写都接受(201);300 字符也接受 |
| tag | `["a:b"]` 接受;`PATCH` upstream 会**整体替换** tags,不能只传一个字段 |
| 重复 POST 同一 target | **409**(同一地址不能重复建,没有 upsert) |

## 前面几轮已测过的 Admin API 规则(3.0.1 与 3.9.2 一致)

- `POST /upstreams/{u}/targets` 201,重复 409;`PATCH /upstreams/{u}/targets/{id}` 只传 `weight` 返回 200 且 tag 保留;`DELETE` 物理删除 204,重复 404。按地址或按 `id` 都实测过。
- 列表默认每页 100、`size` 最大 1000;`next` 是路径,原样再请求可翻页(1005 个 target 实测:第一页 1000、第二页 5)。
- `GET`/`DELETE` 带 `Content-Type: application/json` 且 body 不是对象 → Kong 返回 500(之前记的「列表 GET 返回 500」是测试脚本的问题,已撤回)。
- `GET /services?host=…` 不起过滤作用;IPv6 target 要按 `id` 或列表里补零的小写串改删,按原始串会 404。

## 对设计的影响

1. **下线实例必须用 `PATCH weight=0`,不能「再追加一条权重 0 的记录」** —— 后者在 Kong 3.x 直接 409。
2. 组件**不做优雅摘流**:weight 0 和 DELETE 都不等在途请求结束。要「先摘后等再删」得自己排两步。
3. **「实例全空」不是内部问题**:upstream 下一个 target 都没有,数据面就是 503。所以空实例策略(`empty_grace_sec`)默认取「等 5 分钟再摘」,「马上摘」会真的把服务打成 503。
4. `weight=0` 与 `DELETE` 在 3.x 上流量行为等价(都立刻停流量)。差别在状态:`weight=0` 的记录留在 target 列表里,直到有人删它,`DELETE` 会把记录删掉。设计第 10 节原来选 `weight=0`,理由是「Kong 2.x 上 DELETE 会让更早的记录重新生效」;这条在 Kong 2.8.1 上实测**不成立**(2.8.1 一个地址只有一条记录,`DELETE` 是物理删除,见 `kong-2.8.1-targets.md`),2.x 上 `DELETE` 同样安全。owner 2026-11-30 已定:第一批只支持 Kong 3.x,下线用 `DELETE`。
