# 贡献指南

## 开发环境

- JDK 21、Maven Wrapper（`./mvnw`）。
- 可选：VS Code Dev Containers（`.devcontainer/`，或 `devcontainer up --workspace-folder .`）或 `docker compose -f compose/docker-compose.yml up -d` 启动本地 Nacos/Kong。`.devcontainer` 默认配置了基础镜像/apt/Maven/DinD 镜像加速，容器内可直接运行 Docker 与 Testcontainers。

## 质量门禁

提交前必须执行：

```bash
./mvnw spotless:apply
./mvnw verify
```

可选的真实容器端到端测试（需要 Docker）：

```bash
./mvnw -Pit verify
```

在 Dev Container 内运行完整 E2E：

```bash
devcontainer up --workspace-folder .
devcontainer exec --workspace-folder . ./mvnw -B -ntp -Pit verify
```

这组测试会启动 PostgreSQL、Kong 3.9.2/3.0.1、Nacos 2.5.5/3.3.1 容器，覆盖 `FullStackE2EIT` 与 `RestartE2EIT` 的全部端到端场景；开发时可用 `-Pit -Dit.excludes=none -Dtest=FullStackE2EIT#<method> test` 只跑单个场景。
门禁包含：JUnit 测试、Spotless（Palantir Java 格式 + 导入排序）、Checkstyle（单文件 ≤800 行、方法 ≤50 行、禁止通配导入/空 catch/`IllegalCatch` 等）以及 JaCoCo 行覆盖率 ≥80%。

## 代码约定

- 按设计文档 `docs/design.md` 的模块边界放置代码；不把同步引擎逻辑写进控制器或仓储。
- 新行为必须补测试：同步状态机/重试/空宽限用假实现单测；HTTP 交互用 MockWebServer；管理 API 用 `@SpringBootTest + MockMvc`。
- 凭据只保存名称，不得写进数据库、日志、接口返回或测试固定值；新增凭据路径必须通过 `SecretLookup`。
- 写操作需要审计日志；对外错误统一使用 `ApiException`，错误信息不得包含凭据。
- 设计变更先改 `docs/design.md` 再改代码；源码核对结论与实测记录分别放 `docs/verified-facts.md`、`docs/evidence/`、`probes/`。

## 提交与 PR

- 提交信息使用 `<type>: <摘要>`，`type` 可用 `feat` / `fix` / `test` / `docs` / `style` / `refactor` / `chore`。
- 每个 PR 说明改动、测试方式、是否影响配置/迁移/兼容性。
- 作者不自审：PR 至少由另一位维护者审查后合并。
- 不要提交 `target/`、本地 `data/`、真实地址、账号、token 或内部域名。
