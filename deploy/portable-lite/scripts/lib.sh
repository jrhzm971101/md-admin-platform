#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ENV_FILE="${RUNTIME_ENV_FILE:-$ROOT/config/runtime.env}"
NAMESPACE=md-admin-platform
TAG="${IMAGE_TAG:-v20261211}"
JAVA_BASE_IMAGE="${JAVA_BASE_IMAGE:-m.daocloud.io/docker.io/library/eclipse-temurin:21-jre}"
NGINX_BASE_IMAGE="${NGINX_BASE_IMAGE:-m.daocloud.io/docker.io/library/nginx:1.27-alpine}"

prepare_common() {
  command -v kubectl >/dev/null 2>&1 || {
    echo "ERROR: 缺少 kubectl" >&2
    exit 1
  }
  command -v curl >/dev/null 2>&1 || {
    echo "ERROR: 缺少 curl" >&2
    exit 1
  }
  [[ -f "$ENV_FILE" ]] || {
    echo "ERROR: 缺少 $ENV_FILE" >&2
    exit 1
  }
  if grep -Eq 'REPLACE_ME|YOUR_SERVER|YOUR_ES_HOST' "$ENV_FILE"; then
    echo "ERROR: config/runtime.env 仍有占位值" >&2
    exit 1
  fi
  kubectl get namespace "$NAMESPACE" >/dev/null
  kubectl -n "$NAMESPACE" get secret md-platform-runtime-secret >/dev/null || {
    echo "ERROR: 共享 Secret 不存在，请先执行 sudo bash scripts/init.sh" >&2
    exit 1
  }

  if command -v docker >/dev/null 2>&1; then
    BUILDER=(docker)
    LOADER=docker
  elif command -v nerdctl >/dev/null 2>&1; then
    NERDCTL_ARGS=(--namespace k8s.io)
    if [[ -S /run/k3s/containerd/containerd.sock ]]; then
      NERDCTL_ARGS=(--address /run/k3s/containerd/containerd.sock --namespace k8s.io)
    fi
    BUILDER=(nerdctl "${NERDCTL_ARGS[@]}")
    LOADER=nerdctl
  else
    echo "ERROR: 需要 Docker 或 nerdctl" >&2
    exit 1
  fi
}

build_java() {
  local service="$1"
  local jar="$2"
  [[ -f "$ROOT/artifacts/jars/$jar" ]] || {
    echo "ERROR: 缺少 artifacts/jars/$jar" >&2
    exit 1
  }
  echo "[build] $service:$TAG"
  "${BUILDER[@]}" build \
    -f "$ROOT/docker/Dockerfile.java" \
    --build-arg JAVA_BASE_IMAGE="$JAVA_BASE_IMAGE" \
    --build-arg SERVICE="$service" \
    --build-arg JAR_FILE="jars/$jar" \
    -t "$service:$TAG" \
    "$ROOT/artifacts"
}

build_frontend() {
  echo "[build] md-frontend:$TAG"
  "${BUILDER[@]}" build \
    -f "$ROOT/docker/Dockerfile.frontend" \
    --build-arg NGINX_BASE_IMAGE="$NGINX_BASE_IMAGE" \
    -t "md-frontend:$TAG" \
    "$ROOT/frontend"
}

load_image_to_k8s() {
  local image="$1"
  local runtime
  runtime="$(kubectl get nodes -o jsonpath='{.items[0].status.nodeInfo.containerRuntimeVersion}' 2>/dev/null || true)"
  case "$runtime" in
    *containerd*)
      if command -v nerdctl >/dev/null 2>&1; then
        if [[ "$LOADER" == "docker" ]]; then
          docker save "$image" | sudo nerdctl "${NERDCTL_ARGS[@]}" load
        fi
      elif command -v ctr >/dev/null 2>&1; then
        if [[ "$LOADER" == "docker" ]]; then
          docker save "$image" | sudo ctr -n k8s.io images import -
        fi
      else
        echo "ERROR: K8s 使用 containerd，但找不到 nerdctl 或 ctr" >&2
        exit 1
      fi
      ;;
  esac
}

render_manifest() {
  local input="$1"
  local output="$2"
  local nacos_addr
  nacos_addr="$(grep '^NACOS_SERVER_ADDR=' "$ENV_FILE" | tail -n 1 | cut -d= -f2-)"
  sed "s|value: nacos:8848|value: ${nacos_addr:-nacos:8848}|g" \
    "$input" >"$output"
}

deploy_java_service() {
  local service="$1"
  local jar="$2"
  local manifest="$3"
  prepare_common
  build_java "$service" "$jar"
  load_image_to_k8s "$service:$TAG"

  local rendered
  rendered="$(mktemp "/tmp/${service}-XXXXXX.yaml")"
  render_manifest "$ROOT/k8s/$manifest" "$rendered"
  kubectl apply -f "$rendered"
  rm -f "$rendered"
  kubectl -n "$NAMESPACE" rollout status "deployment/$service" --timeout=300s
}

deploy_frontend_service() {
  prepare_common
  build_frontend
  load_image_to_k8s "md-frontend:$TAG"

  local rendered
  rendered="$(mktemp "/tmp/md-frontend-XXXXXX.yaml")"
  render_manifest "$ROOT/k8s/md-frontend.yaml" "$rendered"
  kubectl apply -f "$rendered"
  rm -f "$rendered"
  kubectl -n "$NAMESPACE" rollout status deployment/md-frontend --timeout=300s
}
