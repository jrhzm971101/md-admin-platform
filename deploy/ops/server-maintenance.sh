#!/usr/bin/env bash
set -uo pipefail
IFS=$'\n\t'

REPORT_DIR="${MD_MAINTENANCE_REPORT_DIR:-/var/log/md-daily-maintenance}"
REPORT_FILE="${REPORT_DIR}/$(date +%Y-%m-%d_%H%M%S).log"
FAILED=0
WARNED=0

if [[ "${EUID}" -ne 0 ]]; then
  echo "server-maintenance.sh must run as root" >&2
  exit 1
fi

mkdir -p "${REPORT_DIR}"
chmod 750 "${REPORT_DIR}"
ln -sfn "$(basename "${REPORT_FILE}")" "${REPORT_DIR}/latest.log"
exec > >(tee -a "${REPORT_FILE}") 2>&1

exec 9>/run/md-daily-maintenance.lock
if ! flock -n 9; then
  echo "another maintenance run is already active"
  exit 0
fi

section() {
  printf '\n===== %s =====\n' "$1"
}

ok() {
  printf '[OK] %s\n' "$1"
}

warn() {
  WARNED=1
  printf '[WARN] %s\n' "$1"
}

fail() {
  FAILED=1
  printf '[FAIL] %s\n' "$1"
}

check_incluster_http() {
  local namespace="$1"
  local deployment="$2"
  local name="$3"
  local url="$4"
  if kubectl -n "${namespace}" exec "deploy/${deployment}" -- \
      wget -qO- -T 5 "${url}" >/dev/null 2>&1; then
    ok "${name}: ${url}"
  else
    fail "${name}: ${url}"
  fi
}

check_nodeport_http() {
  local name="$1"
  local url="$2"
  local code
  code="$(curl -k -sS -o /dev/null -w '%{http_code}' --max-time 5 "${url}" 2>/dev/null || true)"
  if [[ "${code}" =~ ^[23][0-9][0-9]$ ]]; then
    ok "${name}: HTTP ${code}"
  else
    fail "${name}: HTTP ${code:-unreachable}"
  fi
}

check_tcp() {
  local name="$1"
  local port="$2"
  if timeout 5 bash -c "</dev/tcp/127.0.0.1/${port}" 2>/dev/null; then
    ok "${name}: TCP ${port}"
  else
    fail "${name}: TCP ${port}"
  fi
}

check_optional_redis() {
  local redis_replicas
  redis_replicas="$(
    kubectl -n default get deployment redis \
      -o jsonpath='{.spec.replicas}' 2>/dev/null || true
  )"
  if [[ "${redis_replicas:-0}" == "0" ]]; then
    ok "redis: intentionally disabled (replicas=0)"
  else
    check_tcp "redis" 30379
  fi
}

memory_available_kb() {
  awk '/^MemAvailable:/ {print $2}' /proc/meminfo
}

printf 'server maintenance report\nstarted_at=%s\nhostname=%s\n' \
  "$(date -Is)" "$(hostname)"

section "DISK BEFORE CLEANUP"
disk_before="$(df -P / | awk 'NR == 2 {gsub("%", "", $5); print $5}')"
df -h /
journalctl --disk-usage || true

section "SAFE DISK CLEANUP"
if journalctl --vacuum-size=500M; then
  ok "systemd journal retained at no more than 500M"
else
  warn "systemd journal vacuum failed"
fi

if apt-get clean; then
  ok "APT package cache cleaned"
else
  warn "APT package cache cleanup failed"
fi

if command -v k3s >/dev/null 2>&1; then
  if timeout 180 k3s crictl rmi --prune; then
    ok "unused K3s/containerd images pruned"
  else
    warn "K3s image prune failed or timed out"
  fi
else
  warn "k3s command not found; image prune skipped"
fi

find "${REPORT_DIR}" -type f -name '*.log' -mtime +30 -delete

section "DISK AFTER CLEANUP"
disk_after="$(df -P / | awk 'NR == 2 {gsub("%", "", $5); print $5}')"
df -h /
journalctl --disk-usage || true
printf 'disk_used_before=%s%%\ndisk_used_after=%s%%\n' "${disk_before}" "${disk_after}"

if (( disk_after >= 95 )); then
  fail "root filesystem usage is ${disk_after}%"
elif (( disk_after >= 85 )); then
  warn "root filesystem usage is ${disk_after}%"
else
  ok "root filesystem usage is ${disk_after}%"
fi

section "MEMORY"
mem_total_kb="$(awk '/^MemTotal:/ {print $2}' /proc/meminfo)"
mem_available_before_kb="$(memory_available_kb)"
mem_threshold_kb="$((mem_total_kb * 10 / 100))"
if (( mem_threshold_kb < 131072 )); then
  mem_threshold_kb=131072
fi

free -h
printf 'mem_available_before_kb=%s\nmem_reclaim_threshold_kb=%s\n' \
  "${mem_available_before_kb}" "${mem_threshold_kb}"

if (( mem_available_before_kb < mem_threshold_kb )); then
  warn "available memory is below the reclaim threshold; reclaiming clean page cache"
  sync
  if printf '1\n' > /proc/sys/vm/drop_caches; then
    ok "clean page cache reclaim requested"
  else
    warn "page cache reclaim failed"
  fi
else
  ok "available memory is above the reclaim threshold"
fi

free -h
mem_available_after_kb="$(memory_available_kb)"
printf 'mem_available_after_kb=%s\n' "${mem_available_after_kb}"

if (( mem_available_after_kb < 131072 )); then
  fail "available memory is below 128Mi"
elif (( mem_available_after_kb < mem_threshold_kb )); then
  warn "available memory remains below the reclaim threshold"
else
  ok "available memory recovered to the expected range"
fi

printf '\nTop memory consumers:\n'
ps -eo pid,comm,rss,%mem,%cpu --sort=-rss | head -12

if command -v kubectl >/dev/null 2>&1; then
  printf '\nPod memory usage:\n'
  kubectl top pods -A --sort-by=memory 2>/dev/null | head -16 || true
fi

section "KUBERNETES HEALTH"
not_ready_nodes="$(kubectl get nodes --no-headers | awk '$2 != "Ready" {print $1}')"
if [[ -z "${not_ready_nodes}" ]]; then
  ok "all Kubernetes nodes are Ready"
else
  fail "not-ready nodes: ${not_ready_nodes}"
fi

bad_pods="$(
  kubectl get pods -A --no-headers | awk '
    function pod_ready(value, parts) {
      split(value, parts, "/")
      return parts[1] == parts[2]
    }
    $4 == "Completed" || $4 == "Succeeded" {next}
    $4 != "Running" || !pod_ready($3) {print $1 "/" $2 " ready=" $3 " status=" $4}
  '
)"
if [[ -z "${bad_pods}" ]]; then
  ok "all non-terminal pods are Ready and Running"
else
  fail "unhealthy pods:"
  printf '%s\n' "${bad_pods}"
fi

kubectl get pods -A -o wide

section "SERVICE AVAILABILITY"
check_nodeport_http "frontend" "http://127.0.0.1:30981/healthz"
check_nodeport_http "sandbox-router" "http://127.0.0.1:31080/healthz"
check_tcp "mysql" 30306
check_optional_redis

check_incluster_http "md-admin-platform" "md-gateway" "gateway" \
  "http://md-gateway:18080/actuator/health"
check_incluster_http "md-admin-platform" "md-iam" "iam" \
  "http://md-iam:9090/actuator/health"
check_incluster_http "md-admin-platform" "md-agent-platform" "agent-platform" \
  "http://md-agent-platform:9091/agent-platform/actuator/health"
check_incluster_http "md-admin-platform" "nacos" "nacos" \
  "http://127.0.0.1:8848/nacos/"

section "RESULT"
printf 'finished_at=%s\nwarnings=%s\nfailures=%s\n' \
  "$(date -Is)" "${WARNED}" "${FAILED}"

if (( FAILED != 0 )); then
  echo "status=FAILED"
  exit 1
fi
if (( WARNED != 0 )); then
  echo "status=WARNING"
  exit 0
fi
echo "status=OK"
