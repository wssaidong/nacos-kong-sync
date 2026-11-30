# Nacos → Kong 服务同步组件

[![Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

一个独立服务，将 Nacos 服务实例同步到 Kong 的 Upstream 和 Targets。

## 核心特性

- 支持 Nacos 1.x/2.x/3.x 版本
- 通过 Kong Admin API 写入 Upstream/Targets
- 支持多注册中心、多 Kong 集群管理
- 通过 SQLite 存储配置
- 提供 RESTful API 进行管理

## 安全要求

**仓库中不包含任何真实地址、账号或配置信息**。部署时需通过环境变量提供敏感配置。

## 快速启动

```bash
mvn clean package
java -jar target/nacos-kong-sync-1.0.0-SNAPSHOT.jar \
  --NKS_API_KEY=your_api_key
```

## 配置说明

| 环境变量 | 说明 | 默认值 |
|----------|------|--------|
| `NKS_API_KEY` | 必填：管理 API 的密钥 | - |
| `NKS_LISTEN` | HTTP 服务监听地址 | `:8080` |
| `NKS_DATA_DIR` | 数据存储目录 | `./data` |
| `NKS_SECRET_DIR` | 密钥文件目录 | - |
| `NKS_LOG_LEVEL` | 日志级别 | `INFO` |

详细设计文档见 [docs/design.md](docs/design.md)。