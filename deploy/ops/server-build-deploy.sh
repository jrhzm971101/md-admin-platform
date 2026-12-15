#!/usr/bin/env bash
set -euo pipefail
IFS=$'\n\t'

# 在应用服务器上拉取指定提交，低内存编译一个后端服务，构建镜像并更新 Deployment。
# 用法: server-build-deploy.sh <service> [git-ref] [image-tag]

ROOT="${MD_ROOT:-/apps/md-admin-platform}"
SOURCE_DIR="${MD_SOURCE_DIR:-${ROOT}/source/md-admin-platform}"
BUILD_HOME="${MD_BUILD_HOME:-${ROOT}/build}"
MAVEN_USER_HOME="${MD_MAVEN_USER_HOME:-${BUILD_HOME}/maven}"
REPO_URL="${MD_REPO_URL:-https://github.com/jrhzm971101/md-admin-platform.git}"
NAMESPACE="${MD_K8S_NAMESPACE:-md-admin-platform}"
CONTAINERD_ADDRESS="${MD_CONTAINERD_ADDRESS:-/run/k3s/containerd/containerd.sock}"
JAVA_BASE_IMAGE="${MD_JAVA_BASE_IMAGE:-md-agent-sandbox-runtime:v2-java21}"
SKIP_DEPLOY="${MD_SKIP_DEPLOY:-0}"

usage() {
  cat <<'EOF'
用法:
  server-build-deploy.sh md-agent-platform [git-ref] [image-tag]
  server-build-deploy.sh md-gateway [git-ref] [image-tag]
  server-build-deploy.sh md-iam [git-ref] [image-tag]
  server-build-deploy.sh md-personnel-platform [git-ref] [image-tag]

环境变量:
  MD_REPO_URL        Git 仓库地址
  MD_SOURCE_DIR      服务器构建工作区
  MD_BUILD_HOME      Maven 缓存和构建日志目录
  MD_IMAGE_TAG       自定义镜像标签；默认 build-<commit>
  MD_SKIP_DEPLOY=1   只构建镜像，不更新 Kubernetes
EOF
}

if [[ $# -lt 1 || "$1" == "-h" || "$1" == "--help" ]]; then
  usage
  exit 0
fi

SERVICE="$1"
GIT_REF="${2:-main}"
IMAGE_TAG="${3:-${MD_IMAGE_TAG:-}}"

case "${SERVICE}" in
  md-agent-platform)
    MODULE="agent-platform/md-agent-bootstrap"
    JAR_REL="agent-platform/md-agent-bootstrap/target/md-agent-bootstrap-0.0.1-SNAPSHOT.jar"
    ;;
  md-gateway)
    MODULE="md-gateway"
    JAR_REL="md-gateway/target/md-gateway-0.0.1-SNAPSHOT.jar"
    ;;
  md-iam)
    MODULE="md-iam"
    JAR_REL="md-iam/target/md-iam-0.0.1-SNAPSHOT.jar"
    ;;
  md-personnel-platform)
    MODULE="personnel-platform/md-personnel-bootstrap"
    JAR_REL="personnel-platform/md-personnel-bootstrap/target/md-personnel-bootstrap-0.0.1-SNAPSHOT.jar"
    ;;
  *)
    echo "不支持的服务: ${SERVICE}" >&2
    usage >&2
    exit 2
    ;;
esac

for tool in git java curl; do
  if ! command -v "${tool}" >/dev/null 2>&1; then
    echo "缺少依赖: ${tool}" >&2
    exit 1
  fi
done

JDK_CANDIDATES=(
  "${MD_JAVA_HOME:-}"
  "${JAVA_HOME:-}"
  "/usr/lib/jvm/java-21-openjdk-amd64"
)
JAVA_HOME=""
for candidate in "${JDK_CANDIDATES[@]}"; do
  if [[ -n "${candidate}" && -x "${candidate}/bin/javac" && -x "${candidate}/bin/java" ]]; then
    if "${candidate}/bin/javac" -version 2>&1 | grep -q '^javac 21\.'; then
      JAVA_HOME="${candidate}"
      break
    fi
  fi
done
if [[ -z "${JAVA_HOME}" ]]; then
  echo "未找到 Java 21 JDK（需要 javac）。请安装 openjdk-21-jdk-headless 或设置 MD_JAVA_HOME。" >&2
  exit 1
fi
export JAVA_HOME

mkdir -p "$(dirname "${SOURCE_DIR}")" "${BUILD_HOME}/logs" "${MAVEN_USER_HOME}"

retry() {
  local attempt
  for attempt in 1 2 3 4 5; do
    if "$@"; then
      return 0
    fi
    echo "[RETRY] 第 ${attempt} 次执行失败，等待后重试: $*" >&2
    sleep $((attempt * 4))
  done
  return 1
}

if [[ ! -d "${SOURCE_DIR}/.git" ]]; then
  echo "[BUILD] 初始化源码仓库: ${SOURCE_DIR}"
  retry timeout 120 git \
    -c http.version=HTTP/1.1 \
    -c http.lowSpeedLimit=1000 \
    -c http.lowSpeedTime=20 \
    clone --depth 1 --single-branch --no-checkout "${REPO_URL}" "${SOURCE_DIR}"
fi

echo "[BUILD] 解析远端提交: ${GIT_REF}"
REMOTE_REFS="$(retry timeout 15 git -C "${SOURCE_DIR}" \
  -c http.version=HTTP/1.1 \
  -c http.lowSpeedLimit=1000 \
  -c http.lowSpeedTime=20 \
  ls-remote origin "${GIT_REF}" "refs/heads/${GIT_REF}" "refs/tags/${GIT_REF}" "refs/tags/${GIT_REF}^{}")"
COMMIT="$(printf '%s\n' "${REMOTE_REFS}" | awk 'NF >= 2 { sha = $1 } END { print sha }')"

if [[ -z "${COMMIT}" ]]; then
  retry timeout 90 git -C "${SOURCE_DIR}" \
    -c http.version=HTTP/1.1 \
    -c http.lowSpeedLimit=1000 \
    -c http.lowSpeedTime=20 \
    fetch --depth 1 --prune origin "${GIT_REF}"
  COMMIT="$(git -C "${SOURCE_DIR}" rev-parse FETCH_HEAD)"
elif ! git -C "${SOURCE_DIR}" cat-file -e "${COMMIT}^{commit}" 2>/dev/null; then
  echo "[BUILD] 本地缺少 ${COMMIT}，拉取增量"
  retry timeout 90 git -C "${SOURCE_DIR}" \
    -c http.version=HTTP/1.1 \
    -c http.lowSpeedLimit=1000 \
    -c http.lowSpeedTime=20 \
    fetch --depth 1 --prune origin "${GIT_REF}"
  COMMIT="$(git -C "${SOURCE_DIR}" rev-parse FETCH_HEAD)"
else
  COMMIT="$(git -C "${SOURCE_DIR}" rev-parse "${COMMIT}^{commit}")"
fi
SHORT_COMMIT="$(git -C "${SOURCE_DIR}" rev-parse --short=12 "${COMMIT}")"
IMAGE_TAG="${IMAGE_TAG:-build-${SHORT_COMMIT}}"
IMAGE="${SERVICE}:${IMAGE_TAG}"
LOG_FILE="${BUILD_HOME}/logs/${SERVICE}-${SHORT_COMMIT}.log"

git -C "${SOURCE_DIR}" checkout --detach --force "${COMMIT}"
chmod +x "${SOURCE_DIR}/mvnw"

export MAVEN_USER_HOME
export MAVEN_OPTS="${MAVEN_OPTS:--Xmx384m -XX:+UseSerialGC}"
MAVEN_GOALS=(package)
if [[ "${MD_CLEAN_BUILD:-0}" == "1" ]]; then
  MAVEN_GOALS=(clean package)
fi

START_EPOCH="$(date +%s)"
echo "[BUILD] service=${SERVICE} commit=${SHORT_COMMIT} module=${MODULE}"
echo "[BUILD] Maven 缓存=${MAVEN_USER_HOME}/repository 日志=${LOG_FILE}"

(
  cd "${SOURCE_DIR}"
  nice -n 10 ./mvnw -B -ntp -T1 \
    -s deploy/ops/maven-settings.xml \
    -Dmaven.repo.local="${MAVEN_USER_HOME}/repository" \
    -pl "${MODULE}" -am "${MAVEN_GOALS[@]}" \
    -Dmaven.test.skip=true \
    -Dstyle.color=never
) 2>&1 | tee "${LOG_FILE}"

JAR_FILE="${SOURCE_DIR}/${JAR_REL}"
if [[ ! -f "${JAR_FILE}" ]]; then
  echo "[FAIL] 未生成 JAR: ${JAR_FILE}" >&2
  exit 1
fi

REGISTRY=(sudo -n nerdctl --address "${CONTAINERD_ADDRESS}" --namespace k8s.io)
BUILD_CONTAINER="${SERVICE}-server-build-$$"
TARGET_JAR="/app/${SERVICE}.jar"

cleanup_container() {
  "${REGISTRY[@]}" rm -f "${BUILD_CONTAINER}" >/dev/null 2>&1 || true
}
trap cleanup_container EXIT

cleanup_container
"${REGISTRY[@]}" image inspect "${JAVA_BASE_IMAGE}" >/dev/null
"${REGISTRY[@]}" run -d --net none --user 0 --name "${BUILD_CONTAINER}" \
  --entrypoint /bin/sh "${JAVA_BASE_IMAGE}" -c "sleep infinity" >/dev/null
"${REGISTRY[@]}" exec "${BUILD_CONTAINER}" mkdir -p /app
"${REGISTRY[@]}" exec "${BUILD_CONTAINER}" rm -rf /home/sandbox/nacos
"${REGISTRY[@]}" cp "${JAR_FILE}" "${BUILD_CONTAINER}:${TARGET_JAR}"
"${REGISTRY[@]}" commit \
  --change "CMD []" \
  --change "ENTRYPOINT [\"/usr/bin/java\",\"-jar\",\"${TARGET_JAR}\"]" \
  "${BUILD_CONTAINER}" "${IMAGE}" >/dev/null
cleanup_container
trap - EXIT

echo "[IMAGE] ${IMAGE}"

if [[ "${SKIP_DEPLOY}" == "1" ]]; then
  echo "[SKIP] MD_SKIP_DEPLOY=1，不更新 Kubernetes"
else
  sudo -n k3s kubectl -n "${NAMESPACE}" set image "deployment/${SERVICE}" "${SERVICE}=${IMAGE}"
  sudo -n k3s kubectl -n "${NAMESPACE}" rollout status "deployment/${SERVICE}" --timeout="${MD_ROLLOUT_TIMEOUT:-420s}"
fi

END_EPOCH="$(date +%s)"
echo "[DONE] service=${SERVICE} commit=${SHORT_COMMIT} image=${IMAGE} elapsed=$((END_EPOCH - START_EPOCH))s"
