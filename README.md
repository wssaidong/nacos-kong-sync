# nacos-kong-sync

把 Nacos 上的服务实例同步成 Kong 的 Upstream 和 Targets。

- 设计方案:[docs/design.md](docs/design.md)(Java 版,20 节 + 附录)——**开工依据**
- 完整参考:[docs/design-full-2026-11-30.md](docs/design-full-2026-11-30.md)(另一份更长的合并版:故障分析、容量与性能、上线运维、证据清单);两版的差异和取舍写在 design.md 的附录 B
- 源码核对结论:[docs/verified-facts.md](docs/verified-facts.md)
- 实测记录:[docs/evidence/](docs/evidence/)(Kong 数据面行为、Kong 2.8.1 的 target 行为、Nacos 各版本接口路径)
- 状态:第一阶段「实测」进行中,实测记录写在 `probes/`

## 这是什么

一个独立运行的服务。你通过它的管理 API 登记 Nacos 注册中心、Kong 集群和订阅,它把订阅服务的可用实例写成 Kong 的 Upstream 和 Targets。

- 只写 Upstream 和 Targets。Service、Route 仍然由原来的流程管理。
- Kong 第一批只支持 3.x(实例下线用 DELETE);2.x 放第二批。
- Nacos 1.x、2.x、3.x 同时接入:2.x/3.x 用官方 Java 客户端收「变了」的信号,实例列表每次用 HTTP 现拉;1.x 只有 HTTP 轮询。
- 组件自带管理 API(API Key 鉴权)和 SQLite 存储,一个实例集中管多个 Kong 集群。
- 组件挂了不影响流量:Kong 保留最后一刻的 targets。

## 技术栈

Java 21 · Spring Boot 4 · Maven · SQLite(spring-jdbc)· Micrometer · JUnit 5 · Testcontainers

## 怎么跑(开发中)

```bash
mvn verify          # 编译 + 测试 + 覆盖率门禁
mvn spring-boot:run # 启动(管理 API 默认 :8080)
```

环境变量:`NKS_API_KEY`(必填)、`NKS_LISTEN`(默认 `:8080`)、`NKS_DATA_DIR`(默认 `./data`)、`NKS_SECRET_DIR`、`NKS_LOG_LEVEL`。

## 许可

Apache-2.0,见 [LICENSE](LICENSE)。仓库里只放通用代码,不放任何集群地址、账号或内部域名。
