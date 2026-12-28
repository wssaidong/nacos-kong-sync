---
name: nacos-kong-sync
description: Operate nacos-kong-sync, the service that keeps Kong upstreams/targets in step with Nacos service instances; use this skill when installing, configuring, operating, or troubleshooting Nacos-to-Kong target synchronization.
---

# nacos-kong-sync

Syncs Nacos service instances into Kong Upstreams and Targets. A single deployment watches Nacos, maintains Kong's load-balancing state (Upstream/Target entries only — Services and Routes stay managed by your existing workflow), exposes an admin API with SQLite storage, a web console on port 8080, and can fan out to multiple Kong clusters. Nacos 1.x/2.x/3.x are supported side by side; Kong 3.x only (probed at registration, non-3.x rejected with `422`).

## Install

Requirements: JDK 21 to build/run from source; Docker for container deployment. Default listen port is `8080`; `NKS_API_KEY` must be set or everything except `/actuator/health` returns `401`.

Docker (image from GHCR, tag matches the release):

```bash
docker run --rm -p 8080:8080 \
  -e NKS_API_KEY=dev-key \
  -e NKS_DATA_DIR=/data \
  -v nks-data:/data \
  ghcr.io/wssaidong/nacos-kong-sync:0.5.0
```

Local compose environment (Nacos 2.5.5 / 3.3.1, Kong 3.9.2 + PostgreSQL 16) — dependencies only, or with the app itself built from the repo Dockerfile:

```bash
docker compose -f compose/docker-compose.yml up -d                          # deps only
docker compose -f compose/docker-compose.yml --profile app up -d --build   # app included
```

Compose ports: Kong Admin `8001`, Kong Proxy `8000`, Nacos 2.x `8848` (gRPC `9848`), Nacos 3.x `18848` (gRPC `19848`), app `8080`. All compose credentials are one-off local placeholders.

Helm (Kubernetes, single replica enforced — SQLite + `.nks-lock` do not allow scale-out):

```bash
kubectl create secret generic nacos-kong-sync-api-key \
  --from-literal=api-key='replace-with-a-long-random-key'
helm install nacos-kong-sync charts/nacos-kong-sync \
  --set existingSecret=nacos-kong-sync-api-key
# Or from GHCR OCI (after a tagged release):
helm install nacos-kong-sync oci://ghcr.io/wssaidong/charts/nacos-kong-sync \
  --version 0.2.0 \
  --namespace nacos-kong-sync --create-namespace \
  --set existingSecret=nacos-kong-sync-api-key
```

CLI binary: `bin/nks` is a thin client over the admin API (never touches the data dir), packaged in the same jar. Build once, then run:

```bash
./mvnw package                    # produces target/nacos-kong-sync-<version>.jar
bin/nks --help                    # locates the jar in ../target/ or ../lib/, or set NKS_JAR
```

Key environment variables: `NKS_API_KEY` (required), `NKS_LISTEN`/`NKS_PORT` (default `8080`), `NKS_DATA_DIR` (default `./data`), `NKS_SECRET_DIR` (credential files; Kong/Nacos configs store only the file name), `NKS_LOG_LEVEL`, `NKS_LOG_FORMAT` (`ecs`/`logstash`/`gelf`). Full list in the README.

## Quickstart

Minimal path: start the service → register Kong + Nacos + one subscription → verify targets appear in Kong.

```bash
# 1. Start (from source; or use compose --profile app / Helm above)
NKS_API_KEY=dev-key NKS_DATA_DIR=./data ./mvnw spring-boot:run

# 2. Register a Kong cluster (version is probed; Kong 3.x only)
curl -sS -X POST http://127.0.0.1:8080/api/v1/kong-clusters \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"kong-local","admin_url":"http://127.0.0.1:8001"}'

# 3. Register a Nacos registry (version probed and credentials verified with a real query)
curl -sS -X POST http://127.0.0.1:8080/api/v1/registries \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"nacos-local","addresses":["127.0.0.1:8848"],"transport":"poll"}'

# 4. Create a subscription (default upstream name: nacos.<registry>.<namespace>[.<group>].<service>)
curl -sS -X POST http://127.0.0.1:8080/api/v1/subscriptions \
  -H 'X-API-Key: dev-key' -H 'Content-Type: application/json' \
  -d '{"name":"demo","kong_cluster":"kong-local","registry":"nacos-local","services":["demo-svc"]}'

# 5. Verify the sync
curl -sS -H 'X-API-Key: dev-key' http://127.0.0.1:8080/api/v1/subscriptions/demo/status
# state "synced" per service; cross-check Kong directly:
curl -sS http://127.0.0.1:8001/upstreams/nacos.nacos-local.public.demo-svc/targets
```

`services` accepts a name array (auto-named upstream), an object mapping service → explicit upstream name (needs `adopt_existing: true` to take over an existing upstream), or `"*"` for Higress-style wildcard auto-discovery (paginated service list, `consumers:` filtered out, dynamic add/remove).

## Daily operations

**Subscription management** — CLI examples (every command also exists as a REST endpoint and an MCP tool):

```bash
export NKS_API_KEY=dev-key
bin/nks subscription list --kong kong-local --registry nacos-local
bin/nks subscription get demo
bin/nks subscription update demo --services '["a","b"]'    # only submitted fields change
bin/nks subscription delete demo --cleanup --dry-run       # preview cleanup; drop --dry-run to execute
bin/nks subscription status demo
bin/nks subscription events demo --service demo-svc --limit 20
```

Subscription behavior knobs: `empty_grace_sec` (default `300`; `0` removes immediately after a 5-second recheck; `-1` never removes), `adopt_existing`, advanced `upstream_config` (algorithm/hash/healthchecks), and `sync_policy` — weight strategy (`weight_strategy`: `scale` default Nacos weight ×100 / `raw` / `normalize` / `fixed` + `fixed_weight`), instance filters (`filters.metadata_include`/`metadata_exclude`/`clusters_include`/`clusters_exclude`), target tags (`target_tags.from_metadata`/`fixed`), graceful drain (`drain_sec`), upstream config drift convergence (`reconcile_upstream_config`).

**Manual reconciliation** — the reconciler runs on a 30-second cycle; force it when needed:

```bash
curl -sS -X POST 'http://127.0.0.1:8080/api/v1/subscriptions/demo/sync' -H 'X-API-Key: dev-key' -d '{}'
bin/nks subscription sync demo                              # full subscription
bin/nks registry notify nacos-local --services a,b          # trigger per-service reconcile after out-of-band instance changes
```

**Drain** — set `sync_policy` `drain_sec` so deregistered instances are zero-weighted first (in-flight requests finish) and `DELETE`d only after the timer; instances re-registering in the window cancel the drain automatically:

```bash
bin/nks subscription update demo --sync-policy '{"drain_sec":60}'
bin/nks subscription status demo    # state "drained" while zero-weighted, "synced" again after removal
```

**Multi-cluster replication rules** — fan one subscription out to other Kong clusters (disaster recovery). Per-target `sync_policy` override (e.g. down-weighted standby), per-target independent backoff, status aggregated per cluster, cleanup covers all targets:

```bash
bin/nks subscription targets list demo
bin/nks subscription targets add demo --kong-cluster kong-dr --sync-policy '{"weight_strategy":"fixed","fixed_weight":10}'
bin/nks subscription targets update demo kong-dr --enabled false
bin/nks subscription targets remove demo kong-dr
# REST: GET/POST /api/v1/subscriptions/{name}/targets, PUT/DELETE /api/v1/subscriptions/{name}/targets/{cluster}
```

## MCP & CLI

`--mcp` mode runs a stdio MCP server exposing 15 tools mirroring the REST API: `subscription_list/get/create/update/delete` (with `cleanup`/`dryRun`), `subscription_status/events/sync`, `subscription_targets_list/add/update/remove`, `registry_list`, `registry_notify`, `kong_cluster_list`. It runs only the tool loop — no web server, no reconciler, no data directory — so the main instance keeps running independently. Claude Code config (`mcpServers` in `~/.claude.json` or project `.mcp.json`):

```json
{
  "mcpServers": {
    "nacos-kong-sync": {
      "command": "java",
      "args": [
        "-jar", "/opt/nacos-kong-sync/nacos-kong-sync-0.5.0.jar", "--mcp",
        "--server", "http://127.0.0.1:8080"
      ],
      "env": { "NKS_API_KEY": "replace-with-your-key" }
    }
  }
}
```

CLI essentials (`--server` defaults to `http://localhost:8080`; auth via `--api-key` or the `NKS_API_KEY` env):

```bash
bin/nks subscription create --name demo --kong-cluster kong-local --registry nacos-local \
  --services demo-svc --namespace public
bin/nks subscription create --name demo-wild --kong-cluster kong-local --registry nacos-local --services '*'
bin/nks registry list
bin/nks cluster list
bin/nks subscription status demo
```

Failures exit non-zero with a readable error on stderr; every level has `--help`. Full endpoint reference: `docs/api.md`, `docs/openapi.yaml`.

## Troubleshooting

**Kong unreachable / write failures** — the component is fail-safe: when Nacos or Kong cannot be reached, Kong is left untouched and traffic keeps flowing on the last successfully synced targets. Writes back off 1/2/4/8/16/30 seconds; a Kong `401/403` pauses writes to that cluster for 60 seconds. Check `bin/nks subscription status demo` (per-service `error`, `pending_writes`, `last_success_at`) and events (`bin/nks subscription events demo`) for the failing calls. A cluster registration that fails version probing returns `422` — confirm the Kong Admin URL is a 3.x Admin API.

**Drift not converging** — five consecutive write rounds with drift on the same service raise a drift alert; status shows `pending_writes` and stale services are flagged after `poll_interval_sec × 3` without a successful reconciliation. Upstream *config* drift (algorithm/hash/healthchecks/slots) is only converged when `sync_policy.reconcile_upstream_config` is enabled. Re-run a manual sync and compare `desired` vs `actual` in the status output; external entities missing the `nacos-sync:<subscription>` tag are never touched (ownership guard).

**Cleanup fails or skips entities** — `DELETE ...?cleanup=true` runs ownership (only upstreams matching the `nacos.<registry>.<namespace>[.<group>].<service>` naming convention) and reference checks (upstreams referenced by a Kong Service are skipped to avoid dangling 503s); skipped items appear in the report's `skipped`/`warnings`. Kong access failure mid-cleanup returns `422` and keeps the local binding — fix Kong, then retry; preview first with `--dry-run` / `dryRun=true`.

**Where are the logs?** Structured JSON to stdout (ECS format by default; `NKS_LOG_FORMAT` switches it, `NKS_LOG_LEVEL` raises verbosity) — read them with `docker logs` / `kubectl logs`. Every admin-API write emits an `audit` line; MCP `--mcp` mode logs to stderr so it never corrupts the stdio protocol. Health and metrics: `/actuator/health` (public), `/actuator/prometheus` (needs `X-API-Key`). A second server instance fails at startup on the `.nks-lock` file in `NKS_DATA_DIR` — by design, SQLite allows only one reconciler.
