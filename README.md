[English](README.md) | [简体中文](README.zh-CN.md)

# nacos-kong-sync

[![GHCR](https://img.shields.io/badge/GHCR-wssaidong%2Fnacos--kong--sync-blue)](https://github.com/wssaidong/nacos-kong-sync/pkgs/container/nacos-kong-sync)
[![skills.sh](https://skills.sh/b/wssaidong/nacos-kong-sync)](https://skills.sh/wssaidong/nacos-kong-sync)

Syncs Nacos service instances into Kong Upstreams and Targets. Runs standalone with a built-in admin API and SQLite storage; a single deployment centrally manages multiple Kong clusters.

Nacos is a service registry and Kong is an API gateway. As instances scale up and down in Nacos, Kong's load-balancing state does not follow on its own — without a tool like this, someone would have to maintain Kong targets by hand. nacos-kong-sync closes that gap: it watches the instances registered in Nacos and applies them to Kong as Upstream/Target entries, so traffic through Kong always lands on instances that are currently registered. Only Upstreams and Targets are written — Services and Routes remain managed by your existing workflow.

## Features

- Writes only Upstreams and Targets; Services and Routes stay managed by your existing flow.
- Kong: 3.x first (the version is probed at registration time; non-3.x is rejected with `422`); instances going offline are removed with `DELETE`.
- Nacos: 1.x, 2.x and 3.x supported side by side. On 2.x/3.x the official Java client receives change notifications, while the instance list is re-fetched over HTTP each time; 1.x is HTTP polling only; `transport=poll` can also be set explicitly.
- Modeled on Higress's Nacos service-registration capabilities: supports `services: "*"` wildcard auto-discovery (paginated service list, `consumers:` filtering, dynamic service add/remove, Nacos 3.x admin service list), registry-level `vport` virtual ports (default plus per-service/upstream overrides), and instance metadata filtering (MCP resources with `register-resource=mcp-bridge` are ignored); see [docs/higress-nacos-parity.md](docs/higress-nacos-parity.md).
- Admin API: CRUD for Kong clusters, Nacos registries, and subscriptions; status queries; manual reconciliation trigger; authenticated with `X-API-Key`.
- CLI and MCP: the `bin/nks` command line and the `--mcp` stdio tool surface are thin clients of the admin API with semantics identical to REST; `--mcp` mode only runs the tool loop — no web/reconciler, no data directory, no `.nks-lock`. The main app additionally serves the same tool surface as a remote MCP endpoint at `/mcp` (streamable HTTP, `X-API-Key` protected) for team-shared AI clients.
- Web console: open `http://<host>:8080/` and enter the `NKS_API_KEY` to visually manage Kong clusters, Nacos registries (including VPort), subscriptions, and target status; supports sync observability (data-consistency rate, expected/actual target diffs, staleness detection, Prometheus metrics, auto refresh), manual sync, responsive layout, and native static assets without external CDN dependencies; subscription detail embeds a "Topology view" (subscription → Nacos instances → Kong targets SVG mapping with three-color status highlights and 2-second auto refresh).
- Storage: SQLite (WAL) + numbered SQL migration scripts; all state in one file — backing it up is the recovery.
- Reliability: when Nacos/Kong cannot be reached, Kong is left untouched; empty results get a 5-second recheck, then removal follows `empty_grace_sec` (default 300s, `0` removes immediately, `-1` never removes); failures back off 1/2/4/8/16/30 seconds; Kong 401/403 pauses writes to Kong for 60 seconds; five consecutive write rounds with drift on the same service raise a drift alert.
- Observability: unified status endpoint + `/actuator/health` + `/actuator/prometheus` metrics; structured JSON logs (ECS by default, switchable).
- Fail-safe: if this component goes down, traffic is unaffected — Kong keeps the targets from the last successful sync.

## Screenshots

The screenshots below come from a real running demo environment (compose with Nacos 2.5.5 + Kong 3.9.2, two subscriptions, multi-instance multi-weight targets, and one drain record); see the PR description and [compose/README.md](compose/README.md) for setup steps.

**Web console** (`http://<host>:8080/`) — subscriptions with live sync status:

[![Subscriptions list](docs/images/console-subscriptions.png)](docs/images/console-subscriptions.png)

Subscription detail drawer: expected/actual target details (Kong target id and weight included):

[![Subscription detail](docs/images/console-subscription-detail.png)](docs/images/console-subscription-detail.png)

Drain in progress: all `analytics-api` instances were deregistered from Nacos, targets are zero-weighted while in-flight requests drain (`drain_sec` timer, removed when it elapses):

[![Drain state](docs/images/console-subscription-drain.png)](docs/images/console-subscription-drain.png)

The subscription detail drawer gained a "Topology view" tab (pure front-end SVG, zero graph libraries): subscription → Nacos instances → Kong targets three-layer mapping with three-color status highlights (online green / draining yellow / drift red), auto-refreshed by a 2-second throttled poll:

[![Subscription topology](docs/images/console-topology.png)](docs/images/console-topology.png)

Draining: after instances go offline in Nacos, Kong targets are zero-weighted awaiting drain — shown as yellow dashed nodes:

[![Drain topology](docs/images/console-topology-drain.png)](docs/images/console-topology-drain.png)

Drift: on a read-only cluster, expected weights differ from actual Kong weights, plus a target on Kong without a Nacos source — red, with a diff list:

[![Drift topology](docs/images/console-topology-drift.png)](docs/images/console-topology-drift.png)

Three boundaries are shown explicitly: no instances / empty subscription / Kong unreachable (see also `docs/images/console-topology-{noinstances,empty,kongdown}.png`):

[![No instances boundary](docs/images/console-topology-noinstances.png)](docs/images/console-topology-noinstances.png)

**CLI (`bin/nks`)** — semantics identical to the REST API:

[![CLI output](docs/images/cli-terminal.png)](docs/images/cli-terminal.png)

## Architecture

```mermaid
flowchart LR
  Admin["Admin / Ops"] -->|"X-API-Key"| Api["Admin API<br/>api/"]
  Cli["Ops terminal<br/>bin/nks CLI"] -->|"X-API-Key"| Api
  AiCli["AI client<br/>--mcp stdio"] -->|"X-API-Key"| Api
  Browser["Browser<br/>Web console"] -->|"public static assets"| Console["static/<br/>Web console"]
  Browser -->|"X-API-Key /api/v1/*"| Api
  Console -.->|"calls the same-origin API"| Api
  Prom["Prometheus"] -->|"scrapes metrics"| Act["Actuator<br/>/actuator/health · /prometheus"]

  subgraph NKS["nacos-kong-sync"]
    Api --> Store["store/<br/>SQLite WAL + migrations"]
    Api --> Mgr["manager/<br/>SubscriptionManager"]
    Mgr --> Eng["sync/<br/>SyncEngine reconciliation state machine"]
    Eng --> Reg["registry/<br/>Nacos HTTP fetch + gRPC notifications"]
    Eng --> KongClient["kong/<br/>KongAdminClient"]
    Eng --> Metrics["metrics/<br/>Micrometer"]
    Api --> Act
  end

  Store --> DB[("SQLite nks.db")]
  Reg --> Nacos["Nacos 1.x / 2.x / 3.x"]
  KongClient --> Kong["Kong 3.x Admin API"]
  KongClient --> KongData["Kong Proxy / data plane"]
  KongData --> Backend["Backend service instances"]
  Secret["NKS_SECRET_DIR / env vars"] -.-> Reg
  Secret -.-> KongClient
```

For the full architecture overview, module dependencies, reconciliation flow, management-plane / fault-isolation sequence diagrams, Higress-style auto-discovery flow, deployment topology, and the SQLite ER diagram, see [docs/architecture.md](docs/architecture.md).

## Tech Stack

Java 21 · Spring Boot 4.2 · Maven 3.9 (Wrapper) · SQLite (spring-jdbc) · Micrometer · JUnit 5 · MockWebServer · Testcontainers · Spotless + Checkstyle + JaCoCo

## Quick Start

Install as an agent skill: `npx skills add wssaidong/nacos-kong-sync` — the operations playbook lives in [skills/nacos-kong-sync/SKILL.md](skills/nacos-kong-sync/SKILL.md).

Requirements: JDK 21 and the Maven Wrapper (`./mvnw` is included in the repo). For local Nacos/Kong integration testing, Docker Compose is available; to use `.devcontainer`, open the repo in VS Code / Dev Containers, or run `devcontainer up --workspace-folder .`.

```bash
# Build, test, run format/static checks, and the coverage gate
./mvnw verify

# Start (default :8080; NKS_API_KEY must be set, otherwise everything except health checks returns 401)
NKS_API_KEY=dev-key NKS_DATA_DIR=./data ./mvnw spring-boot:run
```

Docker:

```bash
docker build -t nacos-kong-sync:local .
docker run --rm -p 8080:8080 \
  -e NKS_API_KEY=dev-key \
  -e NKS_DATA_DIR=/data \
  -v nks-data:/data \
  nacos-kong-sync:local
```

Helm:

```bash
kubectl create secret generic nacos-kong-sync-api-key \
  --from-literal=api-key='replace-with-a-long-random-key'
helm install nacos-kong-sync charts/nacos-kong-sync \
  --set existingSecret=nacos-kong-sync-api-key
```

The chart requires an API key Secret. See the [Helm chart README](charts/nacos-kong-sync/README.md) for `existingSecret`, credentials-directory mounting, persistence, Ingress, and the single-replica/single-PVC constraints. Once a tagged release is published, the chart is also available from GHCR:

```bash
helm install nacos-kong-sync oci://ghcr.io/wssaidong/charts/nacos-kong-sync \
  --version 0.2.0 \
  --namespace nacos-kong-sync --create-namespace \
  --set existingSecret=nacos-kong-sync-api-key
```

Local Nacos 2.5.5 / 3.3.1 and Kong 3.9.2 (DB-backed) + PostgreSQL:

```bash
docker compose -f compose/docker-compose.yml up -d
# Bring this component up together:
docker compose -f compose/docker-compose.yml --profile app up -d --build
```

All compose accounts, passwords, and tokens are one-off local placeholders — do not use them in production.

### Environment Variables

| Variable | Default | Description |
| --- | --- | --- |
| `NKS_API_KEY` | empty | Required. The `X-API-Key` value for the admin API and `/actuator/prometheus`; can also be placed in a `NKS_SECRET_DIR/NKS_API_KEY` file |
| `NKS_LISTEN` | `8080` | Listen port; supports `8080` or `:8080` |
| `NKS_PORT` | `8080` | Fallback port configuration used when `NKS_LISTEN` is not set |
| `NKS_DATA_DIR` | `./data` | SQLite file and nacos-client cache directory |
| `NKS_SECRET_DIR` | empty | Credentials directory; Kong/Nacos config stores only file names (`secret_env`); read order: environment variables → files in this directory |
| `NKS_LOG_LEVEL` | `INFO` | Log level |
| `NKS_LOG_FORMAT` | `ecs` | Structured log format: `ecs` / `logstash` / `gelf` |
| `NKS_LIST_TTL_SEC` | `60` | Reserved list-cache TTL setting |
| `NKS_MAX_TARGET_EVENTS` | `10000` | Per-subscription target change event retention limit |
| `NKS_NOTIFICATIONS_QUEUE_CAPACITY` | `1024` | Alert webhook bounded queue capacity; full queue drops the oldest event (issue #29) |
| `NKS_NOTIFICATIONS_TIMEOUT_SEC` | `5` | Per-webhook HTTP delivery timeout |
| `NKS_NOTIFICATIONS_SILENT_WINDOW_SEC` | `300` | Dedup silent window per `(event, subscription[, service])` |
| `NKS_NOTIFICATIONS_WEBHOOKS_0_URL` / `_0_FORMAT` / `_0_EVENTS_0` | empty | Global fallback webhook list (`format`: `dingtalk|wecom|feishu|generic`, default `generic`; `events` defaults to all) |

### Alert Notifications (issue #29)

Subscriptions can carry a `notifications` field (subscription-level wins; PUT applies hot):

```bash
curl -sS -X PUT http://127.0.0.1:8080/api/v1/subscriptions/demo \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"services":["demo-svc"],"notifications":[{"url":"https://oapi.dingtalk.com/robot/send?access_token=xxx","format":"dingtalk"}]}'
```

Triggers: `sync_failed` (≥3 consecutive failures; `sync_recovered` on recovery), `all_instances_cleared`, `drain_timeout`, `drift_unreconciled`, `engine_stopped`, `kong_unreachable`. Delivery is best-effort and never back-pressures sync: bounded queue (drop-oldest when full), single consumer, 3 attempts with 1s/5s/25s backoff, `(event, subscription[, service])` dedup within the silent window. Formats: `generic` raw JSON (unified payload, Alertmanager-compatible) plus DingTalk/WeCom/Feishu card adapters. See `docs/api.md` for the payload schema and examples.

### First Use

```bash
# 1. Register a Kong cluster (the Admin API is probed for its version on create)
curl -sS -X POST http://127.0.0.1:8080/api/v1/kong-clusters \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"kong-local","admin_url":"http://127.0.0.1:8001"}'

# 2. Register a Nacos registry (version is probed and credentials verified with a real query on create)
curl -sS -X POST http://127.0.0.1:8080/api/v1/registries \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"nacos-local","addresses":["127.0.0.1:8848"],"transport":"poll"}'

# 3. Create a subscription (default upstream name: nacos.<registry>.<namespace>.<service>)
curl -sS -X POST http://127.0.0.1:8080/api/v1/subscriptions \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"demo","kong_cluster":"kong-local","registry":"nacos-local","services":["demo-svc"]}'

# 4. Check status
curl -sS -H 'X-API-Key: dev-key' http://127.0.0.1:8080/api/v1/subscriptions/demo/status
```

For the full endpoint reference, error codes, and response examples, see [docs/api.md](docs/api.md); the OpenAPI definition is in [docs/openapi.yaml](docs/openapi.yaml).

## CLI (bin/nks)

The `nks` CLI shares the `client/` thin-client module with MCP; it only calls the admin API and never touches the local data directory, with semantics identical to REST. Global options: `--server` (default `http://localhost:8080`) and `--api-key` (or the `NKS_API_KEY` environment variable).

```bash
# Prerequisite: the server is running with its NKS_API_KEY set (client and server share the variable name)
export NKS_API_KEY=dev-key

bin/nks subscription list --kong kong-local --registry nacos-local
bin/nks subscription get demo
bin/nks subscription create --name demo --kong-cluster kong-local --registry nacos-local \
  --services demo-svc --namespace public
bin/nks subscription update demo --services '["a","b"]'   # only submitted fields change
bin/nks subscription delete demo --cleanup --dry-run      # cleanup preview; drop --dry-run to execute
bin/nks subscription resume demo --action resume_sync      # recover a cleaning_failed subscription (or continue_cleanup)
bin/nks subscription status demo
bin/nks subscription events demo --service demo-svc --limit 20
bin/nks subscription sync demo
bin/nks registry list
bin/nks registry notify nacos-local --services a,b
bin/nks cluster list
```

Failures exit non-zero with a readable error on stderr; every level has `--help` (`nks --help`, `nks subscription --help`, `nks subscription create --help`, ...). `bin/nks` locates the main jar in sibling `../target/` or `../lib/` (override with `NKS_JAR`); you can also run `java -jar nacos-kong-sync.jar subscription list` directly.

## MCP (--mcp)

`--mcp` mode exposes the same REST capabilities as MCP tools to AI clients (stdio transport, implemented with the official `io.modelcontextprotocol` Java SDK, which shares Jackson 3 with Spring Boot 4.2). This mode only runs the stdio tool loop: no web/reconciler is started, no data directory is read or written, and `.nks-lock` is untouched — the nks main instance keeps running independently, so AI clients starting/stopping MCP processes per session never interfere with the reconciler singleton.

Tool surface (16 tools, mirroring the CLI): `subscription_list` / `subscription_get` / `subscription_create` / `subscription_update` / `subscription_delete` (`cleanup`, `dryRun` arguments) / `subscription_resume` (`action`: `resume_sync` or `continue_cleanup`, for subscriptions in `cleaning_failed` state) / `subscription_targets_list` / `subscription_targets_add` / `subscription_targets_update` / `subscription_targets_remove` (multi-cluster replication targets) / `subscription_status` / `subscription_events` / `subscription_sync`, `registry_list` / `registry_notify`, `kong_cluster_list`. When the upstream is unreachable or authentication fails, tools return a readable error result and the process neither crashes nor hangs.

Claude Code configuration example (`mcpServers` in `~/.claude.json` or the project `.mcp.json`, copy-paste ready):

```json
{
  "mcpServers": {
    "nacos-kong-sync": {
      "command": "java",
      "args": [
        "-jar", "/opt/nacos-kong-sync/nacos-kong-sync-0.3.0.jar", "--mcp",
        "--server", "http://127.0.0.1:8080"
      ],
      "env": { "NKS_API_KEY": "replace-with-your-key" }
    }
  }
}
```

### Remote MCP (HTTP)

The main app also exposes the same tool surface as a remote MCP server at `http://<host>:<port>/mcp` (official MCP SDK streamable HTTP transport), so a team shares one always-on instance instead of configuring the stdio launcher per user. The endpoint sits behind the same `X-API-Key` gate as the admin API — send the server's `NKS_API_KEY` in the `X-API-Key` header; requests without or with a wrong key get `401`. The two modes coexist: `--mcp` stdio keeps working unchanged, and both register the identical 16 tools (asserted by tests). MCP tool calls go through the local admin REST layer, so `.nks-lock` semantics are untouched.

Claude Code configuration example (`~/.claude.json` or the project `.mcp.json`, copy-paste ready):

```json
{
  "mcpServers": {
    "nacos-kong-sync": {
      "type": "http",
      "url": "http://127.0.0.1:8080/mcp",
      "headers": { "X-API-Key": "replace-with-your-key" }
    }
  }
}
```

Cursor configuration example (`~/.cursor/mcp.json` or **Settings → MCP → Add MCP server**, type `HTTP`, URL `http://<host>:8080/mcp`, header name `X-API-Key`, value = the server's API key):

```json
{
  "mcpServers": {
    "nacos-kong-sync": {
      "url": "http://127.0.0.1:8080/mcp",
      "headers": { "X-API-Key": "replace-with-your-key" }
    }
  }
}
```

## Web Console

After startup, open `http://<host>:8080/` in a browser (the port is set by `NKS_LISTEN` / `NKS_PORT`), and unlock with the `NKS_API_KEY` configured on the server:

- **Overview**: Kong cluster / registry / subscription / per-service sync metrics, the errors and empty results that need attention, and a subscription status overview;
- **Sync observability**: auto refresh (5/10/30 seconds or off), data-consistency rate, expected vs. actual target diffing (missing / extra / weight mismatch), staleness detection (more than `poll_interval_sec × 3` with no successful reconciliation for at least 30 seconds), pending-write statistics, consistency filters (all / data inconsistent / possibly stale / errors and pending), plus a Prometheus key-metrics summary (`nks_targets`, `nks_subscription_synced`, `nks_reconcile_total`, `nks_service_state`, `nks_last_success_timestamp`); supports per-service manual sync and a subscription detail drawer;
- **Kong clusters**: create/edit/delete, connectivity and version detection, mounted subscription status; authentication takes only a header name and a credential env-var/file name — real secrets are never saved;
- **Nacos registries**: create/edit/delete, version/transport/context-path/credential configuration, Higress-style VPort (default port plus per-service/upstream overrides), connectivity and mounted subscription status;
- **Subscriptions**: create/edit/delete, explicit service list or custom upstream mapping, wildcard `*` auto-discovery, empty-result grace, `adopt_existing`, advanced upstream config (algorithm/hash/healthchecks);
- **Sync details**: per-service status, reason, error, last success time, expected/actual targets (including Kong target id and weight); manual sync can be triggered per service or for all;
- **Security**: the console page and `/assets/*` are publicly hosted but contain no secrets; all `/api/v1/*` still require `X-API-Key`. The API key is kept in `sessionStorage` by default (current tab session); checking "Remember" stores it in local `localStorage`; "Lock console" clears it at any time;
- **No build dependencies**: pages use native HTML/CSS/ES Modules, with no external fonts/CDN — usable offline or on intranets, and adapts to desktop and mobile layouts.

Console source lives in `src/main/resources/static/` (`index.html`, `assets/app.js`, `assets/api.js`, `assets/ui.js`, `assets/styles.css`, `favicon.svg`). The API key is only sent to this service as the `X-API-Key` request header; it never appears in the page HTML or logs.

## Grafana dashboard

The application exposes Prometheus metrics at `/actuator/prometheus` (protected by the same `X-API-Key`). The bundled Grafana dashboard (34 panels in seven groups: sync loop, consistency, target changes, events, health, engine) is shipped in the Helm chart at `charts/nacos-kong-sync/files/grafana-dashboard.json`.

**Path 1 — kube-prometheus-stack sidecar (recommended in cluster):** the chart can render the dashboard as a ConfigMap labeled `grafana_dashboard: "1"`. With `grafana-sidecar` dashboards enabled and `sidecar.dashboards.enabled=true` + `sidecar.dashboards.label=grafana_dashboard`, the sidecar auto-loads ConfigMaps carrying that label **from the Grafana namespace** (`sidecar.dashboards.searchNamespace` controls scope). Enable via:

```console
helm upgrade --install nacos-kong-sync charts/nacos-kong-sync \
  --set grafanaDashboard.enabled=true
```

**Path 2 — manual import:** import `charts/nacos-kong-sync/files/grafana-dashboard.json` in Grafana (**Dashboards → New → Import**, Grafana 9+; pick your Prometheus datasource when prompted and pick the `subscription` variable values as needed). On first import, Grafana prompts for the data source — choose the Prometheus that scrapes the app.

**Verify:** after enabling, check the rendered ConfigMap and the sidecar pickup:

```console
kubectl get configmap <release>-dashboard -o jsonpath='{.metadata.labels.grafana_dashboard}{"\n"}{.data}{"\n"}' | head
```

then find the dashboard in Grafana (**Dashboards → Nacos Kong Sync**), where the `subscription` template variable filters all panels to one or more subscriptions.

Screenshots from the live demo environment (Prometheus 2.53 scraping the app, Grafana 11.4, real sync loop with instance churn):

![Sync loop and consistency](docs/images/grafana-sync-loop.jpeg)

![Target changes and events](docs/images/grafana-target-changes.jpeg)

![Health and engine state](docs/images/grafana-engine.jpeg)

## Documentation

Most of the linked documents are currently written in Chinese.

- Design kickoff doc: [docs/design.md](docs/design.md)
- Full reference version: [docs/design-full-2026-11-30.md](docs/design-full-2026-11-30.md)
- Source-verified facts: [docs/verified-facts.md](docs/verified-facts.md)
- Measurements/evidence: [docs/evidence/](docs/evidence/), [probes/](probes/)
- Admin API: [docs/api.md](docs/api.md), [docs/openapi.yaml](docs/openapi.yaml)
- Higress Nacos capability comparison: [docs/higress-nacos-parity.md](docs/higress-nacos-parity.md)
- Architecture diagrams (Mermaid): [docs/architecture.md](docs/architecture.md)
- Helm chart: [charts/nacos-kong-sync/README.md](charts/nacos-kong-sync/README.md)
- Contributing guide: [CONTRIBUTING.md](CONTRIBUTING.md)
- Security policy: [SECURITY.md](SECURITY.md)
- Changelog: [CHANGELOG.md](CHANGELOG.md)

## Development and Testing

```bash
./mvnw verify                  # Build + unit/integration tests + Spotless + Checkstyle + JaCoCo (≥80%)
./mvnw -Pit verify             # Additionally run full E2E with real containers (requires Docker)
./mvnw spotless:apply          # Apply Palantir Java format and import ordering
```

- Unit tests use fakes to cover the reconciliation state machine, empty-result grace, backoff, retry, conflict recovery, missing credentials, and read-only branches.
- Admin API tests use MockWebServer to stand in for Kong/Nacos, covering CRUD, auth, error codes, ownership conflicts, and the end-to-end sync path.
- The `-Pit` profile starts real PostgreSQL, Kong 3.9.2 / 3.0.1, Nacos 2.5.5 and Nacos 3.3.1 (auth enabled) via Testcontainers and runs `FullStackE2EIT`, `RestartE2EIT` and `HigressFeaturesE2EIT`: covering end-to-end scenarios 1–17 from design section 14 (multi-cluster / multi-registry isolation, instance registration/deregistration/weight changes, conflict and adoption, the three tiers of empty-result grace, all-unhealthy and protection threshold, stop/delete keeps Kong entities, Nacos/Kong network-fault isolation and recovery, real traffic through the Kong data plane, version matrix, Nacos 2.x/3.x polling and gRPC push channels), plus component restart restoring subscriptions from SQLite with immediate reconciliation, and Higress-style features (wildcard auto-discovery, VPort virtual ports, `mcp-bridge` resource filtering).
- `.devcontainer/` provides an OpenJDK 21 (Ubuntu apt) + Maven Wrapper + Docker-in-Docker + GitHub CLI dev environment, with mirror acceleration enabled by default: the base image is `mcr.m.daocloud.io/devcontainers/base:ubuntu-24.04` (overridable via the `Dockerfile`'s `BASE_IMAGE` arg), apt uses Aliyun Ubuntu mirrors, Maven Wrapper and dependencies use the Aliyun public mirror (`MVNW_REPOURL` + `maven-settings.xml`), and the DinD container's Docker is configured with DaoCloud/1ms.run registry mirrors — handy for quickly bringing up Kong/Nacos/PostgreSQL in-container for E2E. CLI usage: `devcontainer up --workspace-folder .` to start; `devcontainer exec --workspace-folder . ./mvnw -B -ntp -Pit verify` to run the full E2E inside the container.

### Project Structure

```
src/main/java/io/github/wssaidong/nacossync/
  api/        admin API controllers, request/response models, validation, API key filter, audit logging, global exception handling
  client/     admin API thin client (api-client, shared by MCP and CLI)
  cli/        picocli command line (nks, per-level --help)
  mcp/        MCP tool surface shared by stdio (--mcp) and the main app /mcp streamable HTTP endpoint (official MCP Java SDK)
  config/     configuration properties, data-directory preparation, port and shared beans
  domain/     KongCluster, Registry, Subscription, ServiceRef, Instance, Target, UpstreamConfig, UpstreamInfo
  store/      SQLite repositories, numbered SQL migrator (SchemaMigrator)
  manager/    SubscriptionManager lifecycle, SyncEngineFactory
  sync/       SyncEngine reconciliation state machine, InstanceSource/KongGateway interfaces, address normalization
  registry/   Nacos HTTP instance source, version probing, credential resolution, nacos-client notification wrapper
  kong/       Kong Admin API client (pagination/retry/concurrency/auth cooldown)
  naming/     upstream naming and validity checks
  secrets/    environment-variable / credential-directory reading
  net/        outbound HTTP client (TLS verification policy)
  metrics/    Micrometer metrics
src/main/resources/db/migration/  numbered SQL migration scripts
src/main/resources/static/        web console static assets (index.html, assets/*, favicon.svg)
bin/nks                           CLI wrapper script (locates the main jar, runs in client mode)
src/test/java/                     unit tests and MockWebServer integration tests
compose/                           local Nacos/Kong/PostgreSQL integration environment
charts/nacos-kong-sync/           Helm chart (Deployment/Service/PVC/Secret/Ingress, OCI publish)
scripts/                           helper validation scripts (Helm lint/template checks)
.devcontainer/                     dev container configuration
docs/                              design, API, and evidence documents
probes/                            stage-1 measurement probes (standalone Maven module, not part of the production build)
```

## License

Apache-2.0, see [LICENSE](LICENSE). The repository contains only generic code — no cluster addresses, accounts, or internal domain names.
