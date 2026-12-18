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

## 多模态资源

图片、扫描 PDF 和视频画面统一走“资源文本化 + TOS 引用”：

1. PDF 文本页提取正文和内嵌图片；低文本页整页渲染后交给视觉模型；Word 提取正文和内嵌图片；
   独立图片直接解析，视频通过 ArkService 原生 `video_url + fps` 输入交给视频 VLM。
2. 原资源上传 TOS，ES 保存稳定地址 `tos://bucket/key`、`storageKey`、缩略图和页码/时间信息。
   不把会过期的预签名 URL 写入 ES 或可检索正文。
3. 视觉模型生成 `caption` 和 `ocrText`，按原位置写入文档增强文本。后续 BM25、稀疏向量和稠密向量
   都基于同一份增强文本，因此图片内容也能被普通文本问题召回。
4. 回答前由 `RagResourceService` 把稳定 TOS 地址换成短期预览地址；历史记录里的地址过期后，
   页面通过 `GET /api/rag/resources/{resourceId}` 重新签名一次。
5. 删除文档时先读取该文档的资源清单，ES 删除成功后同步清理原图和缩略图，失败只记录日志，
   不回滚用户已经看到的删除结果。

视觉模型通过 `rag.multimodal.vision-model` 配置，当前使用
`doubao-seed-2-0-mini-260428`。图片传 `image_url`，视频传 `video_url` 和 `video-fps`，
由 Ark 服务端完成视频解码与采样；本机不需要安装 FFmpeg。Embedding 模型仍只负责向量化，
不能替代视觉理解模型。

## 流式问答事件

页面使用 `POST /api/rag/answer/stream`，帧结构仍为 `{type, data}`：

1. `run`：queryId、mode、模型/智能体信息；
2. `resource`：命中的图片/视频及短期预览地址，页面可在正文生成前开始加载；
3. `delta`：模型或 Agent 的文本增量；
4. `result`：完整 `RagAnswerResponse`，用于保存历史上限、评测字段和引用；
5. `done`：终态；失败时为 `error` → `done(ERROR)`。

原有 `POST /api/rag/answer` JSON 接口保留，供离线评测和稳定结果回归使用。

## 文档异步入库

上传和链接导入接口只完成“暂存 + 建任务”，返回 HTTP 202 和 `taskId`；后台由
`ragIngestionExecutor` 有界线程池执行解析、VLM、向量化和 ES 写入。

任务表 `md_rag_ingestion_task` 保存所有者、来源、状态、阶段消息、错误和完成时间。状态机为：

```text
QUEUED → PARSING → ANALYZING_MEDIA → EMBEDDING → INDEXING → SUCCEEDED
                                          └──────────────→ FAILED
```

纯文本没有媒体分析阶段时，`PARSING` 直接进入 `EMBEDDING`。任务通过 `workerId + 当前状态`
CAS 领取和推进，保证同一任务不会被多个实例重复消费。上传文件优先暂存在 TOS；没有 TOS 的
本地环境回退到 `rag.ingestion-staging-dir`，任务终态后清理暂存文件。

页面用 `GET /api/rag/ingestion-tasks` 查看最近任务，活跃任务每 2 秒轮询；数据库仍使用英文状态值，
页面映射为中文：排队中、解析文档、分析图文视频、向量化、写入知识库、已完成、失败。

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
