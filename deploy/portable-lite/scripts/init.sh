#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ENV_FILE="${RUNTIME_ENV_FILE:-$ROOT/config/runtime.env}"

command -v kubectl >/dev/null 2>&1 || {
  echo "ERROR: 缺少 kubectl" >&2
  exit 1
}
[[ -f "$ENV_FILE" ]] || {
  echo "ERROR: 缺少 $ENV_FILE，请先复制 config/runtime.env.example" >&2
  exit 1
}
if grep -Eq 'REPLACE_ME|YOUR_SERVER|YOUR_ES_HOST' "$ENV_FILE"; then
  echo "ERROR: config/runtime.env 仍有占位值" >&2
  exit 1
fi

kubectl apply -f "$ROOT/k8s/00-namespace-rbac.yaml"
kubectl -n md-admin-platform create secret generic md-platform-runtime-secret \
  --from-env-file="$ENV_FILE" \
  --dry-run=client -o yaml | kubectl apply -f -

echo "Namespace, RBAC and runtime secret are ready."
echo "Nacos configuration is intentionally not managed by this package."
