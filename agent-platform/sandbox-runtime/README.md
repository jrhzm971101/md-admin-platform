# AgentScope Kubernetes Sandbox Runtime

This Java 21 image implements the AgentScope Kubernetes sandbox runtime contract:

For the complete build/deploy/upgrade/rollback runbook, see
[`../docs/develop/2026-12-05_agent-sandbox-java21-sop.md`](../docs/develop/2026-12-05_agent-sandbox-java21-sop.md).

- `GET /capabilities`
- `POST /execute`
- `POST /upload`
- `GET /download/{path}`
- `GET /list/{path}`
- `GET /exists/{path}`
- `GET /healthz`

Commands execute with POSIX `sh -c` semantics inside `/workspace`. The server
limits execution time, output size, upload size, and confines file APIs to the
workspace directory.

## Build

```bash
docker build -t md-agent-sandbox-runtime:v2-java21 .
```

For a Linux Kubernetes node, also build or export the required architecture:

```bash
docker buildx build \
  --platform linux/amd64 \
  -t your-registry/md-agent-sandbox-runtime:v2-java21 \
  --push .
```

## Local test

```bash
docker run --rm -p 8888:8888 \
  -v "${PWD}/test-workspace:/workspace" \
  md-agent-sandbox-runtime:v2-java21
```

```bash
curl http://localhost:8888/healthz
curl -X POST http://localhost:8888/execute \
  -H 'Content-Type: application/json' \
  -d '{"command":"pwd && echo hello"}'
```

Use the pushed registry image in `SandboxTemplate.spec.podTemplate.spec.containers[].image`.
