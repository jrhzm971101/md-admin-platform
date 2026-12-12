# MD Admin Platform K3s Demo

Every business service runs in its own Deployment and Pod with independent CPU,
memory and ephemeral-storage requests and limits.

## Images

| Service | Image |
|---|---|
| IAM | `md-iam:v20261207` |
| Gateway | `md-gateway:v20261207` |
| Agent | `md-agent-platform:v20261212-r1` |
| Personnel | `md-personnel-platform:v20261207` |
| Frontend | `md-frontend:v20261212` |
| Nacos | `md-nacos-runtime:v20261206`, a no-build tag over the cached Java 21 runtime, directly running `/apps/nacos` |

Nacos is not rebuilt. Its existing installation and embedded data remain under
`/apps/nacos/nacos`.

## Apply

Create the runtime secret containing only sensitive values:

```bash
cd deploy/demo/k8s
kubectl apply -f 00-namespace-rbac.yaml
kubectl -n md-admin-platform create secret generic md-platform-runtime-secret \
  --from-env-file=/apps/md-admin-platform/config/runtime.env \
  --dry-run=client -o yaml | kubectl apply -f -
kubectl apply -f 10-nacos.yaml
kubectl apply -f 20-apps.yaml
kubectl apply -f 30-frontend.yaml
```

Build or refresh the five business/frontend images with:

```bash
/apps/md-admin-platform/demo/images/build-images.sh
```

## Verify

```bash
kubectl -n md-admin-platform get pod,svc,pvc
kubectl -n md-admin-platform top pod
kubectl -n md-admin-platform rollout status deploy/nacos
kubectl -n md-admin-platform rollout status deploy/md-iam
kubectl -n md-admin-platform rollout status deploy/md-gateway
kubectl -n md-admin-platform rollout status deploy/md-agent-platform
kubectl -n md-admin-platform rollout status deploy/md-personnel-platform
kubectl -n md-admin-platform rollout status deploy/md-frontend
```

Frontend entry point: `http://106.53.145.158:30981/`.

Nacos Console: `http://106.53.145.158:30981/next/`.

Redis runs in the `default` namespace, reuses the `redis-data` PVC and is
limited to `500m CPU / 192Mi` with an internal Redis `maxmemory` of `128mb`.
