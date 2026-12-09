#!/usr/bin/env bash
set -euo pipefail

ROOT=/apps/md-admin-platform
DEMO_ROOT="$ROOT/demo"
TAG="${IMAGE_TAG:-v20261209}"
NERDCTL=(sudo nerdctl --address /run/k3s/containerd/containerd.sock --namespace k8s.io)

build_java_image() {
  local name="$1"
  local jar="$2"
  local container="${name}-image-build"
  local entrypoint="[\"/usr/bin/java\",\"-jar\",\"/app/${name}.jar\"]"

  "${NERDCTL[@]}" rm -f "$container" >/dev/null 2>&1 || true
  "${NERDCTL[@]}" run -d --net none --user 0 --name "$container" \
    --entrypoint /bin/sh md-agent-sandbox-runtime:v2-java21 -c "sleep infinity"
  "${NERDCTL[@]}" exec "$container" mkdir -p /app
  "${NERDCTL[@]}" exec "$container" rm -rf /home/sandbox/nacos
  "${NERDCTL[@]}" cp "$jar" "$container:/app/${name}.jar"
  "${NERDCTL[@]}" commit \
    --change "CMD []" \
    --change "ENTRYPOINT $entrypoint" \
    "$container" "$name:$TAG"
  "${NERDCTL[@]}" rm -f "$container"
}

build_java_image md-iam "$ROOT/jars/md-iam.jar"
build_java_image md-gateway "$ROOT/jars/md-gateway.jar"
build_java_image md-agent-platform "$ROOT/jars/md-agent-platform.jar"
build_java_image md-personnel-platform "$ROOT/jars/md-personnel-platform.jar"

FRONTEND_CONTAINER=md-frontend-image-build
"${NERDCTL[@]}" rm -f "$FRONTEND_CONTAINER" >/dev/null 2>&1 || true
"${NERDCTL[@]}" run -d --net none --name "$FRONTEND_CONTAINER" \
  --entrypoint /bin/sh m.daocloud.io/docker.io/library/nginx:1.27-alpine \
  -c "sleep infinity"
"${NERDCTL[@]}" cp /apps/md-platform-frontends/html/. \
  "$FRONTEND_CONTAINER:/usr/share/nginx/html"
"${NERDCTL[@]}" cp "$DEMO_ROOT/images/default.conf" \
  "$FRONTEND_CONTAINER:/etc/nginx/conf.d/default.conf"
"${NERDCTL[@]}" commit "$FRONTEND_CONTAINER" "md-frontend:$TAG"
"${NERDCTL[@]}" rm -f "$FRONTEND_CONTAINER"

"${NERDCTL[@]}" images | grep -E "md-(iam|gateway|agent-platform|personnel-platform|nacos|frontend)"
