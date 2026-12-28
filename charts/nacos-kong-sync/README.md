# nacos-kong-sync Helm Chart

Deploy `nacos-kong-sync` to Kubernetes. The chart runs the same image as the Docker distribution and exposes the admin API, Web console, health endpoint, and Prometheus metrics.

## Prerequisites

- Kubernetes 1.24+
- Helm 3.10+ (compatible with Helm 4)
- A Kong 3.x Admin API reachable from the pod
- A Nacos 1.x/2.x/3.x registry (or an HTTP instance source) reachable from the pod
- An image containing this repository (the default is `ghcr.io/wssaidong/nacos-kong-sync:<appVersion>`, published by `.github/workflows/docker-publish.yml`)

> The chart intentionally runs **one replica**. SQLite (and its WAL files) plus the Nacos client cache live in `/data`, and the application acquires a `.nks-lock` file lock there. A second replica will fail to start, and scaling out requires an external coordination/state design that this project does not currently have. The Deployment uses `strategy: Recreate` and the chart rejects `replicaCount != 1`.

## Install

### From a local checkout

```bash
# 1) Recommended: create the API key Secret yourself
kubectl create secret generic nacos-kong-sync-api-key \
  --from-literal=api-key='replace-with-a-long-random-key'

# 2) Optional: credentials directory used for Kong/Nacos secret_env file names
kubectl create secret generic nacos-kong-sync-secrets \
  --from-literal=KONG_PROD_ADMIN_TOKEN='replace-me' \
  --from-literal=NACOS_PASSWORD='replace-me'

# 3) Install
helm install nacos-kong-sync charts/nacos-kong-sync \
  --set existingSecret=nacos-kong-sync-api-key \
  --set credentials.existingSecret=nacos-kong-sync-secrets
```

### From the GHCR OCI registry (after a tagged release)

The `helm-publish.yml` workflow pushes the chart to `oci://ghcr.io/wssaidong/charts` for tags whose name (`vX.Y.Z`) matches `Chart.yaml` `version`.

```bash
helm install nacos-kong-sync \
  oci://ghcr.io/wssaidong/charts/nacos-kong-sync \
  --version 0.2.0 \
  --namespace nacos-kong-sync --create-namespace \
  --set existingSecret=nacos-kong-sync-api-key \
  --set credentials.existingSecret=nacos-kong-sync-secrets
```

### Quick local install (not recommended for production)

```bash
helm install nacos-kong-sync charts/nacos-kong-sync \
  --set apiKey='replace-with-a-long-random-key'
```

`apiKey` renders a chart-managed Kubernetes Secret, but Helm stores rendered values (including this value) in release history. Prefer `existingSecret` in production.

## Access the Web console

```bash
kubectl port-forward svc/nacos-kong-sync 8080:8080
# Open http://127.0.0.1:8080/ and enter the API key
```

If `ingress.enabled=true`, the Ingress routes `/` to the Web console and `/api/v1/*` to the admin API. Keep the console behind your organization's SSO/reverse proxy if it should not be reachable from outside; static pages contain no secret, but all `/api/v1/*` and `/actuator/prometheus` calls require `X-API-Key`.

Retrieve a chart-managed key:

```bash
kubectl get secret nacos-kong-sync -o jsonpath='{.data.api-key}' | base64 --decode
```

## Credentials directory (`NKS_SECRET_DIR`)

`credentials.existingSecret` is mounted read-only at `credentials.mountPath` (default `/etc/nacos-kong-sync/secrets`). Each key in the Secret becomes a file; in the `kong-clusters` / `registries` API use the file name as `secret_env` (for example `KONG_PROD_ADMIN_TOKEN` or `NACOS_PASSWORD`). The chart sets `NKS_SECRET_DIR` to the mount path automatically. Secret values are never stored in SQLite.

## Persistence and backups

- By default a `ReadWriteOnce` PVC of `1Gi` is created at `/data` and mounted into the container.
- `persistence.keepOnUninstall=true` keeps that PVC when `helm uninstall` removes the release, to prevent accidental loss of subscriptions and cluster configuration. If you reinstall with the same release name, either delete the retained PVC or reuse it with `persistence.existingClaim`.
- To use your own storage class, set `persistence.storageClass`; use `"-"` to explicitly disable dynamic provisioning.
- To disable persistence (data lost when the pod is recreated), set `persistence.enabled=false`; the chart mounts an `emptyDir` at `/data`.
- The container root filesystem is read-only by default; an `emptyDir` is mounted at `/tmp` and `JAVA_OPTS` sets `-Djava.io.tmpdir=/tmp`. All mutable state stays under `/data`.

## Prometheus metrics

`/actuator/prometheus` is protected by the same `X-API-Key` header as the admin API. Standard `prometheus.io/scrape` pod annotations cannot send a custom header, so configure Prometheus scraping with a header from a file or use an authenticating proxy:

```yaml
scrape_configs:
  - job_name: nacos-kong-sync
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['nacos-kong-sync.default.svc:8080']
    headers:
      X-API-Key:
        files:
          - /etc/prometheus/nacos-kong-sync-api-key
```

`/actuator/health` is public and is used by the Kubernetes startup/readiness/liveness probes.

## Grafana dashboard

The chart bundles a Grafana dashboard (`files/grafana-dashboard.json`, six panel groups: sync loop, consistency, target changes, event volume, health, engine state) whose queries use only metrics already exposed by `/actuator/prometheus`.

### Path 1: kube-prometheus-stack sidecar (automatic)

Set `grafanaDashboard.enabled=true` and the chart renders a ConfigMap labeled `grafana_dashboard: "1"`. The Grafana sidecar in kube-prometheus-stack watches ConfigMaps with that label and loads the dashboard automatically.

Prerequisites:

- The Grafana pod runs the dashboard sidecar (`grafana.sidecar.dashboards.enabled=true`, default label `grafana_dashboard`). By default the sidecar only searches the namespace Grafana runs in — install the release into that namespace or enable cluster-wide search (`grafana.sidecar.dashboards.searchNamespace=ALL`).
- A Prometheus data source that scrapes `nacos-kong-sync` (see the scraping notes above).

```bash
helm upgrade nacos-kong-sync charts/nacos-kong-sync \
  --set existingSecret=nacos-kong-sync-api-key \
  --set grafanaDashboard.enabled=true
```

Verify:

```bash
kubectl get configmap nacos-kong-sync-dashboard -o jsonpath='{.metadata.labels.grafana_dashboard}'
# → 1, then open Grafana → Dashboards → "Nacos Kong Sync"
```

### Path 2: manual import

Import `charts/nacos-kong-sync/files/grafana-dashboard.json` via Grafana → Dashboards → Import (works for Grafana 9+ and managed/standalone Grafana). Pick your Prometheus data source in the `数据源` selector at the top; the `订阅` selector filters per subscription.

### Customization

- `grafanaDashboard.name` overrides the ConfigMap name; `grafanaDashboard.labels`/`annotations` add metadata.
- `grafanaDashboard.content` replaces the bundled JSON with inline dashboard JSON.

## Alert webhook global defaults (issue #29)

Subscriptions can carry their own `notifications` list (subscription-level wins; see the main README). The chart can also set the global fallback webhooks via values, which map to the `NKS_NOTIFICATIONS_*` environment variables:

```yaml
notifications:
  queueCapacity: 1024      # NKS_NOTIFICATIONS_QUEUE_CAPACITY
  timeoutSec: 5            # NKS_NOTIFICATIONS_TIMEOUT_SEC
  silentWindowSec: 300     # NKS_NOTIFICATIONS_SILENT_WINDOW_SEC
  webhooks:
    - url: https://oapi.dingtalk.com/robot/send?access_token=xxx
      format: dingtalk     # dingtalk | wecom | feishu | generic
      events: []           # empty = all events
```

Webhook URLs usually contain tokens; anything written into values lands in Helm release history. To keep tokens out, leave `url` empty and reference an existing Secret — the chart then renders `NKS_NOTIFICATIONS_WEBHOOKS_<i>_URL` as a `secretKeyRef` to key `webhook-<i>-url`:

```bash
kubectl create secret generic nacos-kong-sync-webhooks \
  --from-literal=webhook-0-url='https://oapi.dingtalk.com/robot/send?access_token=xxx'
```

```yaml
notifications:
  webhooks:
    - format: dingtalk        # url comes from the Secret (webhook-0-url)
  webhooksExistingSecret: nacos-kong-sync-webhooks
```

## Values

| Key | Default | Description |
| --- | --- | --- |
| `replicaCount` | `1` | Must be `1` (single-replica SQLite lock) |
| `image.repository` | `ghcr.io/wssaidong/nacos-kong-sync` | Image repository |
| `image.tag` | `""` | Image tag; defaults to `Chart.appVersion` |
| `image.digest` | `""` | Optional image digest (`sha256:...`); takes precedence over tag |
| `image.pullPolicy` | `IfNotPresent` | Image pull policy |
| `imagePullSecrets` | `[]` | Image pull secrets |
| `existingSecret` | `""` | Existing Secret name containing the API key (recommended) |
| `existingSecretKey` | `api-key` | Key name inside `existingSecret` (also used for chart-managed Secret) |
| `apiKey` | `""` | API key value rendered into a chart-managed Secret; mutually exclusive with `existingSecret` |
| `credentials.existingSecret` | `""` | Optional Secret mounted as the credentials directory (`NKS_SECRET_DIR`) |
| `credentials.mountPath` | `/etc/nacos-kong-sync/secrets` | Mount path for credentials |
| `credentials.defaultMode` | `288` | Secret file mode in decimal (`288` = `0440` octal) |
| `config.logLevel` | `INFO` | `NKS_LOG_LEVEL` |
| `config.logFormat` | `ecs` | `NKS_LOG_FORMAT` (`ecs`/`logstash`/`gelf`) |
| `config.listTtlSec` | `60` | `NKS_LIST_TTL_SEC` |
| `config.maxTargetEvents` | `10000` | `NKS_MAX_TARGET_EVENTS` (per-subscription target event retention) |
| `config.javaOpts` | memory/tmp options | `JAVA_OPTS` |
| `service.type` | `ClusterIP` | Service type |
| `service.port` | `8080` | Service port |
| `service.nodePort` | `""` | Optional NodePort when `service.type=NodePort` |
| `ingress.enabled` | `false` | Enable Ingress for the Web console/admin API |
| `ingress.className` | `""` | IngressClass name |
| `ingress.hosts` | `nacos-kong-sync.example.com` | Ingress hosts/paths |
| `ingress.tls` | `[]` | Ingress TLS configuration |
| `grafanaDashboard.enabled` | `false` | Render the bundled Grafana dashboard as a ConfigMap labeled `grafana_dashboard: "1"` |
| `grafanaDashboard.name` | `""` | ConfigMap name override (`<fullname>-dashboard` by default) |
| `grafanaDashboard.labels` / `annotations` | `{}` | Extra ConfigMap metadata |
| `grafanaDashboard.content` | `""` | Inline dashboard JSON overriding `files/grafana-dashboard.json` |
| `notifications.queueCapacity` | `1024` | `NKS_NOTIFICATIONS_QUEUE_CAPACITY` |
| `notifications.timeoutSec` | `5` | `NKS_NOTIFICATIONS_TIMEOUT_SEC` |
| `notifications.silentWindowSec` | `300` | `NKS_NOTIFICATIONS_SILENT_WINDOW_SEC` |
| `notifications.webhooks` | `[]` | Global fallback webhook list → `NKS_NOTIFICATIONS_WEBHOOKS_<i>_*` |
| `notifications.webhooksExistingSecret` | `""` | Secret providing webhook URLs (`webhook-<i>-url`) when `webhooks[i].url` is empty |
| `persistence.enabled` | `true` | Create/use a PVC for `/data` |
| `persistence.existingClaim` | `""` | Mount an existing PVC instead of creating one |
| `persistence.storageClass` | `""` | StorageClass; `"-"` disables dynamic provisioning |
| `persistence.accessModes` | `[ReadWriteOnce]` | PVC access modes |
| `persistence.size` | `1Gi` | PVC size |
| `persistence.keepOnUninstall` | `true` | Add `helm.sh/resource-policy: keep` to the PVC |
| `serviceAccount.create` | `true` | Create a ServiceAccount |
| `serviceAccount.name` | `""` | ServiceAccount name override |
| `serviceAccount.automountServiceAccountToken` | `false` | Mount a service-account token |
| `podAnnotations` / `podLabels` | `{}` | Extra pod metadata |
| `podSecurityContext` / `securityContext` | non-root, dropped caps, read-only root | Security settings |
| `probes.startup` / `readiness` / `liveness` | `/actuator/health` | Probe settings |
| `resources` / `nodeSelector` / `tolerations` / `affinity` | `{}` / `[]` | Scheduling and resources |
| `extraEnv` / `extraEnvFrom` | `[]` | Additional environment variables |
| `extraVolumes` / `extraVolumeMounts` | `[]` | Additional volumes/mounts |

## Upgrade and uninstall

```bash
helm upgrade nacos-kong-sync charts/nacos-kong-sync \
  --set existingSecret=nacos-kong-sync-api-key \
  --set credentials.existingSecret=nacos-kong-sync-secrets
helm uninstall nacos-kong-sync
```

Because the API key is injected as an environment variable, rotating an existing Secret requires a restart:

```bash
kubectl rollout restart deployment/nacos-kong-sync
```

After upgrading the image or configuration, verify:

```bash
kubectl rollout status deployment/nacos-kong-sync
kubectl port-forward svc/nacos-kong-sync 8080:8080
curl -sS http://127.0.0.1:8080/actuator/health
```

## Validate the chart locally

```bash
./scripts/validate-helm.sh
```

The script runs `helm lint --strict`, renders several value combinations (chart-managed API key, existing Secrets, credentials directory, Ingress, existing PVC, disabled persistence), and verifies that invalid configurations (missing API key, both API key sources, multiple replicas) fail at render time.
