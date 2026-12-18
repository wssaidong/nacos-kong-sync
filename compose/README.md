# 本地联调环境

`docker-compose.yml` 提供本地跑 Nacos 2.5.5、Nacos 3.3.1、Kong 3.9.2（DB-backed，依赖 PostgreSQL 16）的完整环境，也可带上本组件一起启动。

## 启动

```bash
# 只起依赖(Nacos / Kong / PostgreSQL)
docker compose -f compose/docker-compose.yml up -d

# 连同本组件一起起(app 镜像由根目录 Dockerfile 构建)
docker compose -f compose/docker-compose.yml --profile app up -d --build
```

## 端口

| 服务 | 端口 |
| --- | --- |
| Kong Admin API | `localhost:8001` |
| Kong Proxy | `localhost:8000` |
| Nacos 2.5.5 | `localhost:8848`(gRPC `9848`) |
| Nacos 3.3.1 | `localhost:18848`(gRPC `19848`) |
| 本组件(启用 `app` profile) | `localhost:8080` |

## 约定

- 只用本地端口与一次性占位账号/口令/token，不写任何真实集群地址、账号或内部域名。
- Nacos 3.x 镜像启动脚本强检 `NACOS_AUTH_TOKEN` / `NACOS_AUTH_IDENTITY_KEY` / `NACOS_AUTH_IDENTITY_VALUE`，compose 里给的是本地开发占位值。
- Kong 是 DB-backed 模式（DB-less 会拒绝 Admin API 实体写入）；`kong-migrations` 是一次性执行 `kong migrations bootstrap` 的服务。
- 生产部署请用你自己的密钥管理和网络隔离，不要复用这里的任何默认值。
