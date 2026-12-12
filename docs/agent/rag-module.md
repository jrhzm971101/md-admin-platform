# RAG 知识库模块

## 模块边界

RAG 不是单一 Agent 工具，而是由同一套服务支撑的两类入口：

- 页面入口：`/api/rag/**`，负责文档管理、上传、检索、模块概览和 Wiki 同步。
- Agent 工具：`intelligent-retrieval`、`rag-document-processing`、`wiki-sync`。

两类入口共享全量知识读取条件、ES 写入和 RRF 检索实现。

## 用户身份

- Agent 工具从 `RuntimeContext.getUserId()` 直接获取用户，不再手工向上下文写入 `UserContext`。
- 页面接口从认证后的 JWT 获取用户。
- 上传文档写入 `ownerUserId` 和可展示的 `ownerName`：前者用于维护权限，
  后者使用 JWT 的 `display_name`，缺失时退回 `preferred_username`。
- 新文档默认 `visibility=PUBLIC`，页面不再直接展示用户 ID。
- Wiki 页面默认 `visibility=PUBLIC`，可通过 `confluence.visibility` 调整。
- 列表、详情、切片、统计、页面检索、知识问答和 Agent 检索均读取全量知识库，
  不再按上传用户隔离。
- 删除仍按 `ownerUserId` 校验，普通用户只能维护自己上传的文档；超级管理员可以维护全部。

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
| POST | `/api/rag/answer` | 一次完成检索与答案生成；`mode=MODEL/AGENT` | `agent:use` |
| GET | `/api/rag/wiki/status` | Wiki 同步状态 | `agent:use` |
| POST | `/api/rag/wiki/sync` | 增量/全量同步 | `agent:manage` |

## 知识问答模式

`POST /api/rag/answer` 是页面唯一需要的问答接口，调用方不再自行组合
`/api/rag/search` 与 Agent 对话请求。

- `MODEL`：使用同一批检索结果直接调用平台模型，适合基础 RAG 效果评测。
- `AGENT`：使用同一批检索结果调用指定 Agent，适合评测编排、工具和提示词带来的增益。
- 标准回答必须显式传入 `modelRef`，不静默使用平台默认模型，便于固定评测变量。
- Agent 模式必须显式传入 `agentId`，页面从 `/api/agents/options` 选择已装配的 Agent。
- 两种模式共享检索参数、引用顺序和提示词版本；响应包含 `queryId`、命中来源、
  实际模型或 Agent、耗时与 token，便于离线评测和问题定位。
- 每次成功回答写入 `md_rag_answer_record`，保留问题、答案、引用、模型/Agent、
  耗时和 token。记录采用只追加模型，便于后续做固定样本回归评测。
- 页面用户身份来自 JWT；Agent 模式构造的 `RuntimeContext` 用户同样来自该 JWT，
  不接受请求体覆盖。
- ES 暂不可用时只影响检索与问答，文档维护页面同样应展示明确的不可用状态。

## 索引约定

- 索引：`doc_vector`。
- HTTPS 信任证书：`classpath:certs/http_ca_prod.crt`。
- 当前 NLB 后节点证书 SAN 不含 NLB 域名，因此保留证书链校验、仅关闭主机名匹配；NLB 换发带域名证书后应恢复完整校验。
- 自定义 NLB HTTP client callback 时必须同时恢复 Elasticsearch Basic Auth 凭据；
  `setHttpClientConfigCallback` 是替换而不是叠加，遗漏后会表现为
  `security_exception: missing authentication credentials`。
- embedding 与聊天模型使用独立凭据：`spring.ai.model.embedding-api-key`。
- AgentScope 模型传输固定使用 HTTP/1.1，避免 Spring Boot 管理的 Reactor Netty
  版本缺少 `Http2ConnectionLiveness` 时卡死模型流。
- 父文档 ID：`parentDocId`，页面列表按该字段折叠，避免把 chunk 当成文档。
- chunk 的 `title` 保存文档全名，不再拼接“片段N”；片段序号只使用 `chunkIndex`。
  旧索引中的“文档名 - 片段N”会在读取时兼容还原。
- 上传文档 ID：`upload_<user+source hash>`。
- Wiki 页面 ID：`wiki_<confluenceId>`。
- 权限字段：`visibility`、`allowedUserKeys`、`allowedGroupNames` 保留为来源元数据；
  当前读取链路不据此裁剪知识。
- 每次写批次带 `syncRunId`，新 chunk 写入成功后才清理同一父文档的旧 chunk。

## 文本清洗

清洗在切片前和写入前各执行一次，避免噪声先占用 Chunk 长度：

1. 删除控制字符、零宽字符和软连字符。
2. 保护 Markdown 代码块，代码内容不做标点折叠。
3. 移除 HTML/Markdown 标记和无意义符号。
4. 将目录点线还原为空格，例如 `产品介绍........64` → `产品介绍 64`。
5. 折叠连续省略号、重复标点和装饰线，并移除纯符号行与常见页码页脚。
6. 保留段落和列表换行，不再把所有换行压成单行。
7. 切片后过滤目录型 Chunk、标点占比高且有效文字少的 Chunk，并按内容 SHA-256 去重。

代码块、JSON、SQL 等正常技术文本通过代码围栏保护，不参与低质量 Chunk 过滤。

新规则只作用于新入库数据。已有 Wiki 文档需要执行一次全量同步；已有上传文档
因原始文件未归档到 TOS，只能按 ES 中的现有 Chunk 重新清洗并生成向量。

首次部署执行：

```text
agent-platform/md-agent-bootstrap/src/main/resources/db/rag-schema.sql
agent-platform/md-agent-server/src/main/resources/es/doc-vector-mapping.json
```
