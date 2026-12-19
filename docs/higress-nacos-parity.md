# 参考 Higress 的 Nacos 服务发现能力

本组件参考 Higress `registry/nacos`(v1、v2/v3 watcher、`registry/reconcile` 与 `RegistryConfig.VPort`)的 Nacos 服务注册/发现实现，补齐了以下能力。Higress 源码参考位置：`registry/nacos/watcher.go`、`registry/nacos/v2/watcher.go`、`registry/nacos/address/address_discovery.go`、`registry/watcher.go`、`api/networking/v1/mcp_bridge.proto`。

## 1. Nacos 服务自动发现（通配符订阅）

Higress 会按配置的 namespace + groups 分页调用 Nacos 服务列表接口，自动订阅所有服务，并过滤 `consumers:` 前缀的服务；本组件用订阅上的 `services: "*"` 表达同一语义：

```json
{
  "name": "all-in-public",
  "kong_cluster": "kong-prod",
  "registry": "nacos-a",
  "namespace": "public",
  "group": "DEFAULT_GROUP",
  "services": "*",
  "empty_grace_sec": 300,
  "enabled": true
}
```

行为：

- 同步器按 `poll_interval_sec` 周期调用服务列表接口，动态增加服务并启动对账；服务从 Nacos 消失时先触发空结果对账，目标全部摘除并进入 `drained` 后自动从订阅移除。
- 服务列表接口按版本选择：1.x/2.x 用 `/nacos/v1/ns/service/list`（每页 50 条、`namespaceId`/`groupName`/`pageNo`/`pageSize`，按 `count` 翻页）；3.x 用 `/nacos/v3/admin/ns/service/list`（`groupNameParam` + `pageNo`/`pageSize`，带登录 `accessToken`，解析 `data.pageItems[].name`）。
- 过滤规则与 Higress `shouldSubscribe` 一致：跳过空服务名和 `consumers:` 前缀服务。
- upstream 名沿用本组件默认规则 `nacos.<registry>.<namespace>[.<group>].<service>`；显式订阅仍可用服务名到 upstream 名映射保留 Higress 风格的 `<service>.<group>.<namespace>.nacos` 命名。
- 若自动发现出的 upstream 已存在且不是本订阅创建/接管的（Kong 上缺少 `nacos-sync:<订阅名>` 标签），该服务进入 `error` 状态且不会改写已有 upstream。
- 通配符订阅的 `GET /api/v1/subscriptions/{name}/status` 会列出当前已发现的服务及其同步状态；创建/更新的返回中 `discover_all=true`、`services=[]`。
- 一个通配符订阅对应一个 `namespace` + `group`；需要多个 group 时创建多条订阅（与 Higress 在单个 registry 配置里列多个 `nacosGroups` 等价）。

## 2. VPort 虚拟端口

对应 Higress `RegistryConfig.VPort`：为整个注册中心设置默认端口，或按服务名/upstream 名覆盖实例真实端口，解决实例注册端口与实际监听端口不一致的问题。

```json
{
  "name": "nacos-a",
  "addresses": ["nacos-a1.example.com:8848"],
  "vport": {
    "default": 8080,
    "services": [
      {"name": "demo-svc", "value": 9090},
      {"name": "nacos.nacos-a.public.user-svc", "value": 7070}
    ]
  }
}
```

解析顺序与 Higress `GetServiceVport` 一致：先按服务名匹配 `services`（忽略大小写，同时支持 Nacos 服务名和解析出的 upstream 名），不存在则使用 `default`；端口必须为 1..65535，否则返回 400。Kong target 地址使用覆盖后的端口，权重换算不变。

## 3. 实例 Metadata 处理

对应 Higress watcher 对 `register-resource: mcp-bridge` 的处理：

- Nacos 实例的 `metadata` 会被解析进领域模型。
- `metadata["register-resource"] == "mcp-bridge"` 的实例（Nacos MCP 资源记录）不会写入 Kong target；如果一个服务的实例全部被过滤，状态为 `empty`、`reason=all_filtered`，并进入空结果复查/宽限期流程。
- 其它 metadata 保留在实例模型中，当前不参与 Kong upstream/target 写入；需要按 metadata 拆分 upstream 等能力可在此模型上扩展。

## 4. 与 Higress 的差异 / 当前不包含的能力

- 不包含 Higress 的 `nacosAddressServer` 动态地址发现与阿里云 RAM `accessKey`/`secretKey` 认证；当前 Nacos 凭据仍使用 `username` + 环境变量/凭据文件。
- 不包含 Nacos MCP Registry（配置/工具发现、MCP Server 导出）与 console 标签选择器；本组件只维护 Kong Upstream/Targets。
- 通配符订阅的冲突检测以 Kong upstream 标签守卫为主；显式订阅与通配符使用相同默认 upstream 命名时，Kong 已有 upstream 归属会阻止误写。
- 空结果保护仍遵循本组件设计：5 秒复查 + `empty_grace_sec`（300/0/-1），不采用 Higress 的 `updateCacheWhenEmpty` 立即删除语义。

## 5. 自动发现处理流程（Mermaid）

```mermaid
flowchart LR
  A["发现周期到"] --> B["分页拉取 Nacos 服务列表<br/>v1/v2/v3 接口"]
  B --> C["过滤: 跳过空名与 consumers:*"]
  C --> D["新服务: 创建 runtime + upstream 默认命名"]
  D --> E{"transport"}
  E -->|push| F["watch 服务推送事件"]
  E -->|poll| G["poll 周期触发对账"]
  F --> H["SyncEngine 对账"]
  G --> H
  C --> I["服务消失: 触发空结果对账"]
  I --> J["5s 复查 + empty_grace_sec → drained"]
  J --> K["unwatch + 移除 runtime"]
```
