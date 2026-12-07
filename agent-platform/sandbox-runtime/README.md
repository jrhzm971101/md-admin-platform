# AgentScope Kubernetes Sandbox Runtime

This Java 21 image implements the AgentScope Kubernetes sandbox runtime contract:

For the complete build/deploy/upgrade/rollback runbook, see
[`../../docs/changelog/agent/2026-12-05_agent-sandbox-java21-sop.md`](../../docs/changelog/agent/2026-12-05_agent-sandbox-java21-sop.md).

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
  -H 'X-Request-ID: req-local-0001' \
  -H 'X-Trace-ID: trc-local-0001' \
  -d '{"command":"pwd && echo hello"}'
```

Every HTTP response contains `X-Request-ID` and `X-Trace-ID`. Incoming IDs are
reused when they match the safe ID format; otherwise the runtime generates IDs
such as `req-20261207t184512123+0800-sandbox-runtime-post-...` and
`trc-...`. Runtime logs carry requestId, traceId, and `sandbox_id` from the
mandatory SDK header `X-Sandbox-ID`.

Use the pushed registry image in `SandboxTemplate.spec.podTemplate.spec.containers[].image`.
