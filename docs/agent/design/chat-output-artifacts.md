# 对话直接输出文件（Chat Output Artifacts）设计

| 项目 | 内容 |
| --- | --- |
| 日期 | 2026-12-15 |
| 状态 | 已实现：HARNESS 产物导出/任意沙箱文件上传 + TOS 预签名直链下载 |
| 适用范围 | 控制台对话、HARNESS Agent、会话历史恢复 |
| 前置能力 | `ChatStreamService` 的 SSE 对话、平台工具上下文注入、TOS、Sandbox、JWT/Agent 资源鉴权 |
| 本期不包含 | 飞书/企微文件推送、在线编辑、文件预览器、沙箱 `/workspace` 之外的路径读取 |

当前实现已完成对话产物闭环：`artifact-export-text/json/csv` 与 `artifact-upload-file` 仅自动装配到 HARNESS Agent（普通 REACT Agent 不绑定）；文件上传 TOS 后登记 MySQL，通过 SSE 推送 `artifact` 帧。`downloadUrl` 优先返回 TOS 短时预签名直链，浏览器直连对象存储下载；预签名不可用时回落平台鉴权代理。历史会话按 `turnId` 恢复。

## 1. 目标与边界

让 Agent 在对话中生成的真实文件，像文本回答一样直接显示在回答下方：

```text
用户提出任务
  -> Agent 调用平台文件工具
  -> 平台生成文件，或将沙箱 `/workspace` 中已有文件上传 TOS
  -> MySQL 登记可下载的 Artifact
  -> SSE 推送 artifact 文件卡片
  -> 前端直接使用 TOS 预签名链接下载（失败时回落鉴权代理）
  -> 刷新或重新打开会话后仍能看到并下载
```

“直接输出文件”不是把二进制内容 Base64 塞进模型文本或 SSE。模型只看到文件元数据，文件正文始终保存在对象存储中，由平台控制生成、保存、鉴权和下载。

首期要完成四条不变式：

1. 只有 TOS 上传成功且元数据登记为 `READY` 后，文件才算生成成功。
2. 模型不能决定文件归属、对象路径或下载地址。
3. 下载必须重新做用户、Agent、会话和 Artifact 归属校验。
4. 文件属于一次稳定的 Assistant Turn，不能只属于一条可能因确认或恢复而变化的执行 `runId`。

## 2. 现状与缺口

当前对话 SSE 只定义了 `run / delta / thinking / tool / confirm / done / error`，没有文件事件。`ChatRequest` 中的附件是用户输入，框架工具结果也只是模型可读文本，两者都不能作为 Assistant 输出的可信凭据。

Sandbox 可以在 `/workspace` 中创建文件，Runtime 也具备下载端点，但这是执行环境的内部能力，不能直接变成控制台下载入口。工作区 TOS 快照保存的是整个会话的运行态 tar 包，工作区配置仓库保存的是可维护配置 revision，两者都不适合存放用户下载的聊天产物。

因此需要新增独立的 Chat Artifact 领域，不与用户上传附件、工作区配置或 Sandbox 快照混用。

## 3. 身份与关联模型

### 3.1 `ownerId`、`sessionId` 和 `turnId`

`ownerId` 使用平台统一身份适配器解析出的当前调用主体，不直接采用请求体里的 `userId`。`x-operator` 是否可信、如何映射到控制台主体，继续由现有网关和授权层决定。文件工具只接收已经解析完成的不可变主体。

`sessionId` 标识对话记忆分区。它可以在请求中传入，但不能单独作为资源授权依据；服务端用 `(rootAgentName, ownerId, sessionId)` 验证会话归属。

`turnId` 是平台分配的稳定 Assistant Turn 标识。一次用户发言生成一个 `turnId`，以下过程都属于同一个 Turn：

```text
首次执行 run-1 -> 等待工具确认 -> 用户确认 -> 恢复执行 run-2
```

`runId` 继续表示一次实际执行，用于追踪和排障。一个 Turn 可以有多个 `runId`，一个 `runId` 只属于一个 Turn。Artifact 同时记录两者：

- `turnId` 决定文件显示在哪条 Assistant 回答下，也用于历史恢复。
- `runId` 决定文件由哪次执行产生，并沿用到日志、Trace 和审计。

现有 `run` 帧增加 `turnId`。待确认工具快照也保存原始 `turnId`，恢复执行时继续使用它。确认请求不能提交或覆盖 `turnId`。

### 3.2 可信工具上下文

沿用 `ScheduleToolContext` 的注入方式，新增不可由模型构造的 `ArtifactToolContext`：

```java
record ArtifactToolContext(
        String rootAgentName,
        String producerAgentName,
        String ownerId,
        String sessionId,
        String turnId,
        String runId) {
}
```

这些字段由 Agent 调用入口写入 `RuntimeContext`，工具适配器在每次实际调用时注入。幂等键在内容和文件名确定后，由平台根据可信上下文、工具名、文件名和内容哈希计算，不由模型提供。子 Agent 调用文件工具时继承相同的 `ownerId / sessionId / turnId / runId`，并只记录实际执行者 `producerAgentName`，不能扩大文件访问范围。

工具参数中不出现 `ownerId`、`storageKey`、`downloadUrl`、`status`。如果运行上下文缺少必要字段，工具直接拒绝执行，不生成“归属为默认用户”的文件。

### 3.3 历史消息关联

`runId` 不足以恢复历史：一次回答经过工具确认后可能有两个 `runId`。因此对话持久化必须能回答“哪些消息属于 `turnId`”。

目标契约是现有会话消息视图为新消息附带服务端生成的 `turnId`。平台只保存 Turn 与已持久化消息标识的轻量绑定，不复制消息正文。实现时先核对 AgentScope 状态存储是否保留稳定的消息 ID 和 metadata；不能保留时，在状态适配层增加绑定记录，不能按消息下标或时间戳猜测。

旧消息没有 `turnId` 时保持原样，它们本来也没有 Artifact。新消息缺少稳定绑定时不得开放文件输出。

## 4. 总体结构

新增 `artifact` 领域，放在 Agent Server 模块，与聊天、工作区和 Sandbox 保持边界：

| 组件 | 职责 |
| --- | --- |
| `ArtifactToolContext` / 工具适配器 | 从可信运行上下文调用 Artifact 服务 |
| `ArtifactExportTool` | 接收结构化内容并生成文本、JSON、CSV，后续增加文档格式 |
| `ArtifactSandboxPublishTool` | 只从受控输出目录读取 Harness 已生成的文件 |
| `ArtifactFileGenerator` | 按明确格式生成文件，负责公式、宏和格式校验 |
| `ArtifactRepository` | 保存 Turn、配额、Artifact 状态和幂等记录 |
| `ArtifactObjectStore` | 在 TOS 中写入、读取、校验和删除不可变对象 |
| `ArtifactService` | 校验、预留配额、生成、上传、登记、失败补偿 |
| `ArtifactQueryService` | 按当前主体和 Turn 查询文件，生成下载描述 |
| `ArtifactDownloadService` | 重新鉴权并流式代理 TOS 对象 |

`ChatStreamService` 不解析工具返回的文本。工具调用结束时，它按当前 `runId` 查询已经提交为 `READY` 的 Artifact 并推送新增项；流收口前再查一次，防止工具结束事件和登记提交出现边界遗漏。数据库是事实源，SSE 只是即时通知。

## 5. 数据模型

### 5.1 Turn 与消息绑定

新增 `md_chat_turn`，只记录对话轮次的平台控制信息：

| 字段 | 说明 |
| --- | --- |
| `turn_id` | 平台生成的公开标识，主键 |
| `agent_name` / `owner_id` / `session_id` | 资源归属 |
| `latest_run_id` | 最近一次执行，仅用于诊断 |
| `status` | `ACTIVE / WAITING / DONE / ERROR / CANCELLED` |
| `created_at_ms` / `updated_at_ms` | 生命周期时间 |

Turn 到消息的绑定只保存 `turn_id`、持久化消息 ID、角色和顺序。消息内容仍由原有状态存储负责。若状态存储能可靠保存平台 metadata，可由适配器直接映射；否则单独增加绑定表，不能让前端根据时间推断。

### 5.2 Artifact 元数据

新增 `md_chat_artifact`，文件正文不进入 MySQL：

| 字段 | 说明 |
| --- | --- |
| `artifact_id` | 后端生成的公开标识，例如 `art-20261215-随机串` |
| `turn_id` / `run_id` | 对话归属和执行归属 |
| `root_agent_name` / `producer_agent_name` | 授权边界和实际生产者 |
| `owner_id` / `session_id` | 当前主体和会话 |
| `file_name` | 清洗后的展示文件名，不直接用于路径 |
| `mime_type` / `size_bytes` / `sha256` | 展示、下载和完整性校验 |
| `storage_bucket` / `storage_key` / `object_version_id` | 私有存储定位，仅服务端可见 |
| `status` | `UPLOADING / READY / FAILED / EXPIRED / DELETING / DELETED` |
| `failure_code` | 不向模型暴露内部细节的失败分类 |
| `operation_key` | 平台生成的幂等键，唯一 |
| `created_at_ms` / `ready_at_ms` / `expires_at_ms` / `deleted_at_ms` | 生命周期时间 |

索引至少覆盖：

- `(root_agent_name, owner_id, session_id, created_at_ms)`：会话历史查询。
- `(run_id, ready_at_ms)`：工具结束后的即时通知。
- `(turn_id)`：Turn 文件聚合。
- `(status, expires_at_ms)`：过期和清理任务。
- `operation_key` 唯一索引：同一次工具操作的重试不会重复登记。

公开 API 不返回 bucket、storage key 或 TOS 密钥；`downloadUrl` 返回的是单对象、短 TTL 的预签名 GET 链接（默认 7 天且不超过文件剩余保留期）。`artifact_id` 本身不是授权凭据，平台代理下载仍会重新校验归属。

### 5.3 TOS 对象布局

```text
md-agent-platform/chat-artifacts/{artifact_id}/content
```

对象 key 只由平台生成的安全 ID 组成；Agent、用户、session 和展示文件名都不参与路径拼接，避免同名覆盖、Unicode 归一化和路径穿越。对象保留在私有 TOS 中，加密由 bucket 策略或服务端配置保证。对象一经成功写入不覆盖；同一逻辑文件发生变化应产生新 Artifact。

## 6. 文件生成与发布工具

### 6.1 直接导出工具

直接导出不依赖 Sandbox，当前仅向 HARNESS Agent 自动开放。工具名按用途区分，让模型能看清参数结构：

| 阶段 | 工具 | 输入与输出 |
| --- | --- | --- |
| 首期 | `artifact-export-text` | 文本和文件名，生成 `.txt` |
| 首期 | `artifact-export-json` | JSON 值或 JSON 文本，校验后生成 `.json` |
| 首期 | `artifact-export-csv` | 表头、行、编码约定，生成 `.csv` |
| 后续 | `artifact-export-xlsx` | Sheet、列、行等结构，生成无宏 `.xlsx` |
| 后续 | `artifact-export-docx` | 标题、段落、表格等受限文档结构，生成 `.docx` |
| 后续 | `artifact-export-pdf` | 同一受限文档结构，经服务端渲染生成 `.pdf` |

模型只传内容和期望文件名，不传 MIME、扩展名、二进制或存储参数。服务端根据工具和格式决定最终扩展名与 MIME。

CSV 对以 `= + - @` 开头的单元格默认按普通文本转义，避免电子表格公式注入。Excel 首版只写字符串、数字、布尔和日期类型；公式只能由后续明确的受信模板产生。Office 文件禁用宏、外部链接和嵌入对象。PDF 不接受任意 HTML。

### 6.2 Harness 文件发布工具

Harness 在 Sandbox（或工作区 PVC）内可生成任意文件。现提供 `artifact-upload-file`：模型只提交沙箱内路径（必须位于 `/workspace` 下）和可选展示文件名，平台通过 `SandboxFileTransfer` 直接读取文件字节并上传 TOS，不经过模型上下文或 Base64。

工具保留原扩展名并按扩展名推导 MIME，受单文件/单轮/会话/用户额度与最大字节数限制。路径规范化拒绝 `..` 穿越到 `/workspace` 外；工作区配置、凭据目录等敏感位置不应被发布。任意文件发布已替代早期设想的 `artifact-publish-sandbox-file` 与固定 `outputs/**` 约定。

工具读取的是当前 Turn 实际使用的活跃 Sandbox / 工作区。Sandbox 中断或会话已释放时不能转去读取另一个用户的快照。

### 6.3 工具返回值

成功上传并登记为 `READY` 后，工具才返回元数据；模型不需要也不应该接触文件内容：

```json
{
  "success": true,
  "artifactId": "art-20261215-REPLACE_ME",
  "fileName": "本周运维分析.csv",
  "mimeType": "text/csv",
  "sizeBytes": 4862,
  "sha256": "REPLACE_ME",
  "downloadUrl": "https://<bucket>.tos-cn-beijing.volces.com/...&X-Tos-Signature=..."
}
```

工具失败时返回稳定错误码和面向用户的简短原因，不返回半成品 ID。模型可以文字解释失败，但不能靠自然语言让前端显示文件。

## 7. 提交、一致性与失败补偿

TOS 和 MySQL 不属于同一个事务，不能把“上传成功”和“数据库提交成功”当成一个原子动作。Artifact 使用显式状态机：

```text
预留配额并写 UPLOADING
  -> 写 TOS 不可变对象
  -> HeadObject 校验大小
  -> UPLOADING -> READY
  -> 工具返回、SSE 可通知
```

具体顺序如下：

1. 工具参数先校验；在临时文件中生成内容，同时限制最大写入量并计算 SHA-256。超限立即中止，不创建 TOS 对象。
2. 事务内检查并占用用户、会话和 Turn 配额，以 `operation_key` 创建 `UPLOADING` 记录和 `artifact_id`。
3. 流式上传到确定的 TOS 对象。上传失败则记录 `FAILED`；该对象永远不能下载。
4. 校验对象存在且大小一致，再以条件更新把状态改为 `READY`，写入 `ready_at_ms` 和过期时间。
5. 工具返回成功。`ChatStreamService` 在工具结束和流收口时查询当前 `runId` 下新出现的 `READY` 记录，按 `artifactId` 去重后推送。

如果对象已上传而数据库更新失败，记录停留在 `UPLOADING` 或不存在，下载接口仍不会放行。后台清理任务删除超时的 `UPLOADING / FAILED` 对象，并扫描较旧且没有 `READY` 元数据的孤儿对象。清理按“先确认状态，再删除对象，最后记 `DELETED`”幂等执行。

SSE 断开不代表任务失败。文件已经写入并登记后就属于会话历史；用户之后重新打开会话即可看到。只有生成、上传和登记均未完成时，断线后的后台状态才由工具与执行记录负责收口。

## 8. SSE 协议

`ChatStreamEvent` 增加不可变事件类型 `artifact`，同时给首帧 `run` 增加 `turnId`。Artifact 帧只在记录为 `READY`、未过期且属于当前可信 Turn 时产生：

```json
{
  "type": "artifact",
  "data": {
    "turnId": "turn-20261215-REPLACE_ME",
    "artifactId": "art-20261215-REPLACE_ME",
    "fileName": "本周运维分析.csv",
    "mimeType": "text/csv",
    "sizeBytes": 4862,
    "sha256": "REPLACE_ME",
    "status": "READY",
    "downloadUrl": "/api/agents/ops-agent/chat/artifacts/art-20261215-REPLACE_ME/download"
  }
}
```

事件顺序是工具结束之后、`done` 之前。同一个 `runId` 内按 `artifactId` 去重；确认后恢复产生的新 `runId` 继续沿用相同 `turnId`，因此新文件仍挂到原来的 Assistant 回答。

协议保持向后兼容：新增帧类型和字段，不改变现有帧语义。旧客户端忽略未知帧；新客户端不能从 `delta` 文本中识别“已生成文件”。`done` 表示本次执行收口，不撤销已经登记的 Artifact。

## 9. 下载与查询 API

### 9.1 下载

```text
GET /api/agents/{agentId}/chat/artifacts/{artifactId}/download
```

控制器沿用 Agent 调用所需的平台权限和 Agent 资源授权，再校验：

- Artifact 的 `root_agent_name` 与路径中的 `agentId` 一致。
- 当前可信主体等于 `owner_id`，会话属于当前主体。
- 状态为 `READY` 且当前时间早于 `expires_at_ms`。
- TOS 对象存在，大小与元数据一致。

首期不提供无条件的“超级管理员可下载所有人文件”。若以后增加运维代下载能力，应是独立权限、强制填写原因并产生完整审计，不能混在普通查询中。跨用户访问统一返回 `404`，避免泄露 Artifact 是否存在；已过期或已删除的本人文件返回 `410`。

下载由后端流式代理 TOS，不把整个文件读进内存，也不把私有 TOS 链接或长期凭证交给浏览器。首期不支持 Range。响应设置：

```text
Content-Type: <服务端确认的 MIME>
Content-Length: <登记大小>
Content-Disposition: attachment; filename="fallback.ext"; filename*=UTF-8''<RFC 5987 编码文件名>
X-Content-Type-Options: nosniff
Cache-Control: private, no-store
```

文件名先做 Unicode 规范化，再移除控制字符、路径分隔符和响应头危险字符。内容类型由服务端白名单决定，不相信模型提交的 MIME。每次成功、拒绝和存储失败都写审计日志，记录 `actor / agent / artifact / turn / result`，不记录文件内容。

### 9.2 会话文件列表

```text
GET /api/agents/{agentId}/chat/sessions/{sessionId}/artifacts
```

服务端从当前主体解析所有者并校验会话，不接受查询参数指定 `ownerId`。响应按 `turnId` 分组，包含 `READY`、`EXPIRED`、`DELETED` 等展示状态，只有 `READY` 项带可用的下载地址。这样历史页面能显示“文件已过期”，而不是卡片突然消失。

## 10. 前端合同与交互

Artifact 是 Assistant 输出模型，不复用用户输入附件 `ChatAttachment`：

```ts
interface ChatArtifact {
  artifactId: string;
  turnId: string;
  fileName: string;
  mimeType: string;
  sizeBytes: number;
  sha256: string;
  status: 'READY' | 'EXPIRED' | 'DELETED';
  downloadUrl?: string;
}

interface ChatTurn {
  id: string;
  turnId?: string;
  artifacts?: ChatArtifact[];
  // 现有消息字段保持不变
}
```

`ChatFrameType` 增加 `artifact`。`useChat` 收到事件时按 `turnId` 找到对应 Assistant Turn，再按 `artifactId` 去重追加；同一 Turn 再流式更新文本或继续确认时不清空已有文件。首帧到来时就保存服务端 `turnId`，不能要求前端自行生成。

收到事件后只显示“已生成”还不够，下载必须走当前认证客户端。`api.ts` 使用现有 `apiResponse` 请求 `downloadUrl`，先根据 `Content-Disposition` 取得服务端文件名，再把响应转为 Blob，通过临时 Object URL 触发浏览器下载，最后释放 URL。直接使用 `<a href>` 无法携带当前系统的 Authorization Header，因此不能采用原生跳转。失败时在文件卡片旁显示可操作原因，不重复生成一个临时文件。

历史加载时，文本消息和会话 Artifact 列表可以并行获取，但前端只按服务端 `turnId` 合并，不按时间或文本相似度猜测。旧 Turn 没有 Artifact 时行为不变；已过期文件保留卡片并禁用下载。

## 11. 安全与配额

必须由后端保证以下规则：

- 只有平台文件工具能创建 Artifact，模型不能提交或覆盖归属、状态、对象 key 和 URL。
- 所有查询和下载同时验证当前身份、Agent 权限和资源归属；角色被收回后，原链接也不再可用。
- 直接导出在服务端生成文件，模型不接触二进制和 TOS 凭证；Sandbox 发布只读允许目录的真实文件。
- MIME、扩展名和文件头一致；拒绝可执行文件、脚本、带宏 Office 文件和未知类型。
- 文件名和对象 key 分离；对象 key 只由平台生成的 ID 组成。
- TOS 保持私有，下载从后端流式读取；不缓存需要鉴权的响应。
- 生成内容按文件流计算哈希，不把大文件、Base64 或 Blob 放入 SSE、模型上下文和 MySQL。

首版建议提供以下可配置默认值，实施前通过容量评估确认：

| 限制 | 建议初始值 |
| --- | --- |
| 单个文件 | 20 MiB |
| 每个 Turn | 10 个文件 |
| 每个活跃会话 | 50 个 `READY` 文件 |
| 每个主体未过期总量 | 1 GiB |
| 默认保留期 | 30 天 |

配额检查与预留放在同一数据库事务中，不能只统计前端当前显示的文件数。过期和删除的文件不能继续占用下载额度，但要在孤儿清理和用量统计中可追踪。保留期到期后下载立即失效，后台再慢一点删除 TOS 对象，二者不依赖定时任务恰好准点执行。

## 12. 工程落点

后端主要改动点：

- `ChatStreamEvent`：增加 `artifact` 工厂方法，`run` 增加 `turnId`。
- `ChatStreamService`：分配并传递 Turn 上下文，待确认恢复沿用 `turnId`，在工具结束和收口前查询、去重、推送 Artifact。
- `PendingConfirmation`：持久化原始 `turnId`，恢复时与 `runId` 分开处理。
- Agent 装配：仅 HARNESS 自动获得 `artifact-export-*` 与 `artifact-upload-file`；普通 REACT Agent 不注入并过滤显式误配；没有可信上下文时不暴露写文件工具。
- 新增 Artifact 领域、TOS 适配器、控制器、数据库迁移和后台清理任务。
- 会话消息适配层：为平台新 Turn 提供稳定的 `turnId` 绑定，不改变旧消息的展示。

前端主要改动点：

- `features/chat/model.ts`：新增 Assistant Artifact 类型、Artifact 帧和 Turn 的 `turnId`。
- `features/chat/useChat.ts`：处理新帧、按 Turn 和 Artifact ID 去重、确认恢复时保留挂载关系。
- `features/chat/history.ts`：并行恢复文本与文件，按服务端 Turn 标识合并。
- `features/chat/api.ts`：识别 `http(s)` 预签名直链后直接触发浏览器下载；相对路径仍保留鉴权代理下载。
- `ChatPage.vue`：增加 Assistant 文件卡片、下载中、失败和过期状态；视觉可复用用户附件卡片，不改其数据模型。

日志以 `requestId / runId / turnId / artifactId` 串联，不记录原文件内容或 TOS 凭证。指标至少包括生成成功数、失败分类、上传字节、超限拒绝、下载成功/拒绝、过期量和孤儿清理量。

## 13. 分阶段实施

### 阶段一：最小闭环

实现稳定 Turn 标识、数据表、TOS Artifact Store、`artifact-export-text/json/csv`、`artifact-upload-file`、`artifact` SSE、预签名直链/鉴权代理解析、前端文件卡片和历史恢复。对话帧转换使用 `concatMap` 支持工具结束帧与产物帧一对多输出，避免 `Flux.handle` 对单事件多次 `next` 抛 `Cannot emit more than one data`。

进入实现前先做一个小验证：核对 AgentScope 状态存储对消息 ID/metadata 的保留方式，确定 Turn 与消息的绑定落点。这一步决定历史恢复的实现细节，不能用前端猜测替代。

### 阶段二：办公文档

增加 XLSX、DOCX、PDF 服务端生成器，沿用同一 Artifact 服务与事件。每增加一种格式，同时增加模板约束、文件头校验、公式/外链检查和解析测试，不增加一条独立的存储或下载链路。

### 阶段三：Sandbox 产物发布

为 Harness 增加 `outputs` 目录约定和发布工具。先完成真实路径约束、流式大小限制、类型检测和活跃 Sandbox 绑定，再向模型开放工具。

### 阶段四：平台化能力

在需求和权限模型明确后增加预览、人工删除、内容安全扫描、渠道文件发送、统计告警。它们消费现有 Artifact，不改变对话协议的核心语义。

## 14. 方案取舍

**预签名直链优先，平台代理兜底。** 当前文件统一存私有 TOS，对象不可变、按 `artifact_id` 隔离，`downloadUrl` 返回单对象短 TTL 预签名 GET；大文件下载不占应用 Pod 带宽和连接。签名生成失败时回落平台鉴权代理，保留原有归属校验和可用性。

**按格式提供工具而非一个万能 `write_file` 工具。** CSV、Excel 和 PDF 的安全性、参数结构和校验规则不同。明确工具让模型更容易正确调用，也避免把任意字节生成和任意宿主路径读写开放给模型。

**文件先登记、再推送，历史以数据库为准。** SSE 只服务当前页面，不能承担持久化。断线、刷新或重放时，页面从数据库恢复文件；推送丢失最多影响即时出现时间，不会丢文件或出现无法下载的假卡片。

**先直接导出，再开放 Sandbox 发布。** 直接导出路径短、输入可控，可以先把身份、存储、事件、下载和恢复闭环稳定下来。Sandbox 发布涉及文件系统逃逸和运行态归属，复用同一底座单独引入更安全。

## 15. 验收用例

1. 用户要求生成 CSV，工具返回前文件已是 `READY`；页面在 `done` 前出现卡片，下载内容与原数据一致。
2. 工具等待确认后恢复执行，新 `runId` 生成的文件仍挂在同一个 Assistant Turn，刷新后位置不变。
3. 另一个用户、另一个 Agent 或同一用户的其他会话使用已知 Artifact ID 下载，均得到拒绝，且不泄露资源是否存在。
4. 文件过期或删除后，历史卡片显示对应状态，旧下载地址立即失效。
5. TOS 上传失败、数据库登记失败或大小校验失败时，模型收到失败结果，SSE 不出现 Artifact 帧，下载接口也不可用。
6. 文件成功登记后主动断开 SSE，重新打开历史会话仍能看到并下载文件。
7. 超过单文件、Turn、会话或主体配额时不产生可下载对象；并发请求不能绕过额度。
8. 文件名包含中文、空格、引号和换行时，下载文件名正确且无法注入响应头；包含路径分隔符时不能影响对象路径。
9. Sandbox 发布路径经过 `../`、符号链接或指向内部目录时被拒绝；普通 `outputs` 文件在允许范围内流式上传，不整块读入内存。
10. 旧版本前端收到 `artifact` 帧不影响文本显示；新版本前端连接旧后端时，普通文本和用户上传附件行为保持不变。

## 16. 兼容、开关与回滚

数据库和 SSE 都只增加新表、字段和事件类型，不修改已有附件与工作区快照语义。文件工具由独立功能开关控制，生产默认关闭时仍可部署代码和迁移，不影响现有对话。

如果首期上线后需要回滚，先关闭文件工具和页面下载入口，再回退前端与 SSE 输出；已经登记的元数据和 TOS 文件不立即删除，避免丢失审计线索。确认不再恢复后，由后台任务按正常 TTL 清理。关闭新入口后，旧客户端也不需要理解 `artifact` 帧。

验收目标是先证明“生成、可信登记、即时显示、鉴权下载、历史恢复”五件事闭环，再扩展文件格式和外部渠道。
