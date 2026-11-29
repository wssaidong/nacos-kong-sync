# nacos-kong-sync

把 Nacos 上注册的实例,同步成 Kong 的 Upstream 和 Targets。Service 和 Route 不归它管。

这是一个独立的控制面服务:不在请求路径上,组件挂了流量照走;它只通过 Kong Admin API 写 Upstream 和 Target,不往 Nacos 写任何东西。

## 文档

- [docs/design.md](docs/design.md) —— 完整设计方案。第 0 节是一页结论,第 21 节是还待拍板的事,附录 A 是证据清单(哪些读过源码、哪些是实测、哪些只是推断)。

## 技术栈

Java 21 · Spring Boot 4 · Maven · SQLite

## 现在做到哪

| 阶段 | 内容 | 状态 |
| --- | --- | --- |
| P0 | 实测(第 16.1 节的 5 项)+ 骨架 + 一个最小闭环 | 进行中 |
| P1 | 同步引擎:拉期望、拉实际、比较、写 | 未开始 |
| P2 | 管理 API、SQLite、凭据、只读模式 | 未开始 |
| P3 | 推送通道、版本探测、鉴权、宽限期 | 未开始 |
| P4 | 端到端测试、上线流程、告警、镜像 | 未开始 |

## 跑起来(还没写完)

```bash
mvn -q spring-boot:run
```

配置项见设计文档第 15.1 节。

## 许可

Apache-2.0
