#!/usr/bin/env bash
set -euo pipefail

if [[ "${EUID}" -ne 0 ]]; then
  echo "tune-demo-resources.sh must run as root" >&2
  exit 1
fi

NAMESPACE="${MD_NAMESPACE:-md-admin-platform}"

printf 'Tuning demo workloads in namespace %s\n' "${NAMESPACE}"

kubectl -n default scale deployment redis --replicas=0

kubectl -n "${NAMESPACE}" patch deployment nacos --type=strategic -p \
  '{"spec":{"template":{"spec":{"containers":[{"name":"nacos","args":["-Xms64m","-Xmx256m","-Xmn64m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-XX:MaxMetaspaceSize=160m","-XX:ReservedCodeCacheSize=96m","-Dnacos.standalone=true","-Dnacos.deployment.type=merged","-Dloader.path=/opt/nacos/plugins","-Dnacos.home=/opt/nacos","--add-opens=java.base/java.lang=ALL-UNNAMED","--add-opens=java.base/java.lang.reflect=ALL-UNNAMED","--add-opens=java.base/java.util=ALL-UNNAMED","-jar","/opt/nacos/target/nacos-server.jar","--nacos.core.auth.enabled=false","--nacos.core.auth.admin.enabled=false","--nacos.core.auth.console.enabled=false","--spring.config.additional-location=file:/opt/nacos/conf/","--logging.config=/opt/nacos/conf/nacos-logback.xml","--server.max-http-request-header-size=524288"],"resources":{"requests":{"cpu":"100m","memory":"256Mi","ephemeral-storage":"256Mi"},"limits":{"cpu":"500m","memory":"704Mi","ephemeral-storage":"2Gi"}}}]}}}}'

kubectl -n "${NAMESPACE}" patch deployment md-iam --type=strategic -p \
  '{"spec":{"template":{"spec":{"containers":[{"name":"md-iam","args":["-Xms64m","-Xmx128m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-XX:MaxMetaspaceSize=112m","-XX:ReservedCodeCacheSize=64m","-jar","/app/md-iam.jar"],"resources":{"requests":{"cpu":"50m","memory":"128Mi","ephemeral-storage":"128Mi"},"limits":{"cpu":"300m","memory":"320Mi","ephemeral-storage":"1Gi"}}}]}}}}'

kubectl -n "${NAMESPACE}" patch deployment md-gateway --type=strategic -p \
  '{"spec":{"template":{"spec":{"containers":[{"name":"md-gateway","args":["-Xms64m","-Xmx128m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-XX:MaxMetaspaceSize=112m","-XX:ReservedCodeCacheSize=64m","-jar","/app/md-gateway.jar"],"resources":{"requests":{"cpu":"50m","memory":"128Mi","ephemeral-storage":"128Mi"},"limits":{"cpu":"300m","memory":"320Mi","ephemeral-storage":"1Gi"}}}]}}}}'

kubectl -n "${NAMESPACE}" patch deployment md-agent-platform --type=strategic -p \
  '{"spec":{"template":{"spec":{"containers":[{"name":"md-agent-platform","args":["-Xms256m","-Xmx768m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-XX:MaxMetaspaceSize=256m","-XX:ReservedCodeCacheSize=128m","-jar","/app/md-agent-platform.jar"],"resources":{"requests":{"cpu":"100m","memory":"512Mi","ephemeral-storage":"256Mi"},"limits":{"cpu":"500m","memory":"1536Mi","ephemeral-storage":"2Gi"}}}]}}}}'

kubectl -n default patch statefulset mysql --type=strategic -p \
  '{"spec":{"template":{"spec":{"containers":[{"name":"mysql","args":["--performance-schema=OFF","--max-connections=120","--table-open-cache=200","--innodb-buffer-pool-size=128M"],"resources":{"requests":{"cpu":"100m","memory":"384Mi"},"limits":{"cpu":"1","memory":"704Mi"}}}]}}}}'

kubectl -n "${NAMESPACE}" rollout status deployment/nacos --timeout=180s
kubectl -n "${NAMESPACE}" rollout status deployment/md-iam --timeout=180s
kubectl -n "${NAMESPACE}" rollout status deployment/md-gateway --timeout=180s
kubectl -n "${NAMESPACE}" rollout status deployment/md-agent-platform --timeout=240s
kubectl -n default rollout status statefulset/mysql --timeout=240s

printf '\nCurrent resource usage:\n'
free -h
kubectl top pods -A --sort-by=memory | head -20
