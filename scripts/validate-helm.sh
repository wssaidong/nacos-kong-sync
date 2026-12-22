#!/usr/bin/env bash
set -euo pipefail

chart="charts/nacos-kong-sync"
release="nacos-kong-sync"
tmpdir="$(mktemp -d)"
trap 'rm -rf "$tmpdir"' EXIT

fail() {
  echo "ERROR: $*" >&2
  exit 1
}

expect_contains() {
  local file="$1"
  local pattern="$2"
  grep -q -- "$pattern" "$file" || fail "$file does not contain: $pattern"
}

expect_not_contains() {
  local file="$1"
  local pattern="$2"
  if grep -q -- "$pattern" "$file"; then
    fail "$file unexpectedly contains: $pattern"
  fi
}

echo "[1/8] helm lint --strict"
helm lint --strict "$chart" --set apiKey=ci-test-key >/dev/null

echo "[2/8] default render (chart-managed API key Secret)"
helm template "$release" "$chart" --set apiKey=ci-test-key >"$tmpdir/default.yaml"
expect_contains "$tmpdir/default.yaml" '^kind: Deployment$'
expect_contains "$tmpdir/default.yaml" '^  replicas: 1$'
expect_contains "$tmpdir/default.yaml" '^  strategy:$'
expect_contains "$tmpdir/default.yaml" '^    type: Recreate$'
expect_contains "$tmpdir/default.yaml" '^kind: Secret$'
expect_contains "$tmpdir/default.yaml" '^kind: PersistentVolumeClaim$'
expect_contains "$tmpdir/default.yaml" 'helm.sh/resource-policy: keep'
expect_contains "$tmpdir/default.yaml" 'NKS_API_KEY'
expect_contains "$tmpdir/default.yaml" 'secretKeyRef:'
expect_contains "$tmpdir/default.yaml" 'NKS_DATA_DIR'
expect_contains "$tmpdir/default.yaml" 'mountPath: /data'
expect_contains "$tmpdir/default.yaml" 'mountPath: /tmp'
expect_contains "$tmpdir/default.yaml" 'readOnlyRootFilesystem: true'
expect_contains "$tmpdir/default.yaml" 'runAsUser: 10001'
expect_contains "$tmpdir/default.yaml" 'runAsGroup: 10001'
expect_contains "$tmpdir/default.yaml" 'fsGroup: 10001'
expect_contains "$tmpdir/default.yaml" 'httpGet:'
expect_contains "$tmpdir/default.yaml" 'path: /actuator/health'
expect_contains "$tmpdir/default.yaml" 'NKS_MAX_TARGET_EVENTS'

echo "[3/8] existing secrets, credentials directory, Ingress and existing PVC"
helm template "$release" "$chart" \
  --set existingSecret=existing-api-key \
  --set credentials.existingSecret=existing-credentials \
  --set persistence.existingClaim=existing-data \
  --set ingress.enabled=true \
  --set ingress.hosts[0].host=nks.example.com \
  --set ingress.hosts[0].paths[0].path=/ \
  --set ingress.hosts[0].paths[0].pathType=Prefix \
  >"$tmpdir/existing.yaml"
expect_contains "$tmpdir/existing.yaml" 'name: existing-api-key'
expect_contains "$tmpdir/existing.yaml" 'NKS_SECRET_DIR'
expect_contains "$tmpdir/existing.yaml" 'mountPath: /etc/nacos-kong-sync/secrets'
expect_contains "$tmpdir/existing.yaml" 'secretName: existing-credentials'
expect_contains "$tmpdir/existing.yaml" 'claimName: existing-data'
expect_contains "$tmpdir/existing.yaml" '^kind: Ingress$'
expect_contains "$tmpdir/existing.yaml" 'nks.example.com'
expect_not_contains "$tmpdir/existing.yaml" '^kind: Secret$'
expect_not_contains "$tmpdir/existing.yaml" '^kind: PersistentVolumeClaim$'

echo "[4/8] ephemeral storage"
helm template "$release" "$chart" \
  --set apiKey=ci-test-key \
  --set persistence.enabled=false \
  >"$tmpdir/ephemeral.yaml"
expect_contains "$tmpdir/ephemeral.yaml" 'emptyDir: {}'
expect_not_contains "$tmpdir/ephemeral.yaml" '^kind: PersistentVolumeClaim$'

echo "[5/8] invalid config: missing API key"
if helm template "$release" "$chart" >"$tmpdir/no-key.out" 2>"$tmpdir/no-key.err"; then
  fail "rendering without an API key should fail"
fi
expect_contains "$tmpdir/no-key.err" 'an API key is required'

echo "[6/8] invalid config: both API key sources"
if helm template "$release" "$chart" --set apiKey=x --set existingSecret=y >"$tmpdir/both.out" 2>"$tmpdir/both.err"; then
  fail "rendering with both apiKey and existingSecret should fail"
fi
expect_contains "$tmpdir/both.err" 'either apiKey or existingSecret, not both'

echo "[7/8] invalid config: multiple replicas"
if helm template "$release" "$chart" --set apiKey=x --set replicaCount=2 >"$tmpdir/replicas.out" 2>"$tmpdir/replicas.err"; then
  fail "rendering with replicaCount=2 should fail"
fi
expect_contains "$tmpdir/replicas.err" 'replicaCount=1'

echo "[8/8] invalid config: empty existingSecretKey"
if helm template "$release" "$chart" --set apiKey=x --set existingSecretKey= >"$tmpdir/key.out" 2>"$tmpdir/key.err"; then
  fail "rendering with an empty existingSecretKey should fail"
fi
expect_contains "$tmpdir/key.err" 'existingSecretKey must not be empty'

echo "Helm chart validation passed."
