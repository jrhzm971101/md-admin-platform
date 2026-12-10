# RAG 知识库模块

## 模块边界

RAG 不是单一 Agent 工具，而是由同一套服务支撑的两类入口：

- 页面入口：`/api/rag/**`，负责文档管理、上传、检索、模块概览和 Wiki 同步。
- Agent 工具：`intelligent-retrieval`、`rag-document-processing`、`wiki-sync`。

两类入口共享权限过滤、ES 写入和 RRF 检索实现。

## 用户身份

- Agent 工具从 `RuntimeContext.getUserId()` 直接获取用户，不再手工向上下文写入 `UserContext`。
- 页面接口从认证后的 JWT 获取用户。
- 上传文档写入 `ownerUserId`、`visibility=PRIVATE`、`allowedUserKeys=[当前用户]`。
- Wiki 页面默认 `visibility=PUBLIC`，可通过 `confluence.visibility` 调整。

## 页面 API

| 方法 | 路径 | 用途 | 权限 |
|---|---|---|---|
| GET | `/api/rag/stats` | 文档数、chunk 数、同步状态 | `agent:use` |
| GET | `/api/rag/documents` | 父文档分页列表 | `agent:use` |
| GET | `/api/rag/documents/{documentId}` | 文档详情 | `agent:use` |
| POST | `/api/rag/documents/upload` | multipart 上传 | `agent:use` |
| POST | `/api/rag/documents/import` | URL/服务端路径导入 | `agent:use` |
| DELETE | `/api/rag/documents/{documentId}` | 删除文档全部 chunk | 本人或管理员 |
| POST | `/api/rag/search` | 页面检索联调 | `agent:use` |
| GET | `/api/rag/wiki/status` | Wiki 同步状态 | `agent:use` |
| POST | `/api/rag/wiki/sync` | 增量/全量同步 | `agent:manage` |

## 索引约定

- 索引：`doc_vector`。
- HTTPS 信任证书：`classpath:certs/http_ca_prod.crt`。
- 当前 NLB 后节点证书 SAN 不含 NLB 域名，因此保留证书链校验、仅关闭主机名匹配；NLB 换发带域名证书后应恢复完整校验。
- 父文档 ID：`parentDocId`，页面列表按该字段折叠，避免把 chunk 当成文档。
- 上传文档 ID：`upload_<user+source hash>`。
- Wiki 页面 ID：`wiki_<confluenceId>`。
- 权限字段：`visibility`、`allowedUserKeys`、`allowedGroupNames`。
- 每次写批次带 `syncRunId`，新 chunk 写入成功后才清理同一父文档的旧 chunk。

首次部署执行：

```text
agent-platform/md-agent-bootstrap/src/main/resources/db/rag-schema.sql
agent-platform/md-agent-server/src/main/resources/es/doc-vector-mapping.json
```

全量重建索引并确认所有文档都有权限字段后，将
`retrieval.legacy-documents-public` 设为 `false`，避免无权限字段的历史数据继续被公开访问。
