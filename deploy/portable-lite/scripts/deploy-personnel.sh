#!/usr/bin/env bash
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"
deploy_java_service md-personnel-platform md-personnel-platform.jar md-personnel-platform.yaml
kubectl -n md-admin-platform scale deployment/md-personnel-platform \
  --replicas="${PERSONNEL_REPLICAS:-1}"
kubectl -n md-admin-platform rollout status deployment/md-personnel-platform --timeout=300s
