# 对话进度与会话列表展示设计

| 项目 | 内容 |
| --- | --- |
| 日期 | 2026-12-18 |
| 状态 | 已实现 |
| 范围 | 对话页过程/结论分层、左侧最近会话状态、异步会话名称、右键重命名 |

## 1. 目标

对话页只突出最终交付，中间过程保持可感知但不分散注意力：

```text
思考（默认折叠、低亮度）
  + 执行过程摘要（默认折叠、低亮度）
  + 临时模型文字（最多三行、低亮度）
  → OnAgent final（正常颜色与字重、完整 Markdown）
```

思考和执行过程在前端共用一个折叠区。收到 `final` 时，系统会把工具调用前临时文字补入过程摘要，
并强制收起思考、工具记录和子 Agent 节点；用户展开后仍可查看，最终答案区不受它们占用。

左侧会话不再直接显示技术 `sessionId`，而是显示可读名称；名称在首轮对话创建后由
后台 LLM 异步生成，用户可通过右键菜单重命名。

## 2. SSE 最终结果边界

- `delta` 只表示模型临时流式文字，可能是工具调用前的过程说明。
- `thinking` 是思考增量，页面默认折叠。
- `tool` 只提供工具名和结束状态，页面压成短摘要。
- `final` 只由 `AgentResultEvent` 产生，是唯一进入正式答案区的正文。

前端收到工具开始帧时，会把当前临时文字压成一条过程摘要并清出答案区。旧后端没有
`final` 帧时，`done` 会把最后一段临时文字提升为正式结果，保持兼容。

## 3. 会话状态

会话列表接口在最新一次 run 上返回：

```text
latestRunId
latestStatus
latestEndedAtMs
```

- `latestStatus = running`，或当前页面正在发送/等待后台恢复：右侧显示持续旋转标识。
- 最新 run 已结束，且 `latestEndedAtMs` 晚于该会话上次查看基线：右侧显示红点。
- 点击会话后把当前完成时间记为已读，红点消失。
- 浏览器用 `localStorage` 保存已读时间；升级后第一次出现的旧终态会话以当前结束时间
  建立基线，不会把所有历史会话标红。
- 有运行中会话时列表每 2 秒刷新；空闲时低频刷新，以发现其它入口启动的后台运行。

## 4. 会话名称

### 创建与异步生成

1. 首轮对话在请求线程插入 `title = 新会话`、`title_source = AUTO`、
   `title_status = PENDING`。
2. 向独立有界线程池 `chatTitleExecutor` 投递一次标题任务，不等待 LLM。
3. 后台线程调用平台默认模型（可用 `agent-platform.chat-title.model-ref` 覆盖），
   Prompt 要求只输出 8～20 字左右的短标题。
4. 成功时仅当记录仍为 `AUTO + PENDING` 才更新标题并置 `READY`；失败置 `FAILED`，
   页面继续显示“新会话”。

LLM 调用失败、超时或线程池饱和都不影响真实对话。

### 人工重命名

右键会话选择“重命名”，调用：

```text
PUT /api/sessions/title
{ "userId": "...", "sessionId": "...", "title": "..." }
```

重命名写入 `title_source = USER`、`title_status = READY`。后台异步任务的条件更新
只接受 `AUTO + PENDING`，因此模型慢返回时也不可能覆盖人工标题。

## 5. 数据与降级

元数据表为 `md_chat_session_meta`，主键 `(owner_id, session_id)`；`owner_id` 空串代表
原 run 的 `userId` 为 NULL。表尚未迁移时：

- 对话与会话列表继续工作；
- 标题降级为“未命名会话”；
- 重命名接口返回明确错误，提示先执行迁移脚本。

迁移脚本：`db/chat-session-title-schema-2026-12-18.sql`。

## 6. 页面表现

左侧会话项：

- 第一行：记忆灯、会话标题、右侧运行转圈或完成红点。
- 第二行：相对时间、执行次数、被截短的用户标识。
- `sessionId` 仅在悬停提示及会话详情中保留，不再占据主标题位置。

会话记录页同样以标题为主、`sessionId` 为小字副标题。

## 7. 验证重点

- `delta → tool → final` 不会把工具前说明混入最终答案。
- `done` 时能兼容没有 `final` 的旧后端。
- 运行中、终态未读、已读清除的状态投影正确。
- 自动标题插入后只投递一次后台任务；人工标题能赢得异步竞态。
- 会话列表在标题表未迁移时仍能返回。

## 8. 消息归档与压缩隔离

对话页历史不再长期依赖可变的 `AgentState.context`，新增：

- `md_chat_archive_turn`：Turn 状态和关联 run。
- `md_chat_archive_message`：只追加用户输入和最终回答，包含 `context_message_id` 与 `turn_id`。

写入顺序：

```text
模型执行前：归档用户输入，Turn=RUNNING
AgentResult：归档完整最终回答，Turn=COMPLETED
归档提交成功后才发送 final/done
```

消息 ID 使用确定性哈希，重复执行不会产生重复用户消息或最终回答。失败、取消只更新 Turn
状态，不伪造最终回答。

历史接口 `GET /api/sessions/messages` 优先读取归档。旧会话尚无归档时，前端回落读取
AgentState 的可见尾部；旧会话下一次继续前，后端把尚未被压缩掉的用户/最终回答迁移进归档。
从模型上下文里过滤 `__compaction_summary__` 与 synthetic 消息，它们永远不能冒充用户输入。

因此：

- Compaction 只改变模型工作记忆，不再删除页面历史。
- 思考、工具参数/结果、子 Agent 全文和压缩摘要不进入用户归档。
- `context_message_id` 为后续核对“归档消息仍存在或被 `covered_messages` 覆盖”保留关联。
- 新归档上线前的已压缩前缀无法从 context 恢复，这是现有数据的不可逆损失。

## 9. Harness 子 Agent 结果语义

`AgentResultEvent` 的框架语义是“某一次 Agent 调用结束”。因此：

- 子 Agent 的内部调用会向调用方产生自己的结果。
- 子 Agent 结果是父 Harness 的任务/工具结果，不直接成为主对话的 `final`。
- 父 Harness 收到结果后可以继续做多轮 reasoning、调度其它子 Agent；最终只有根调用的
  `AgentResultEvent` 进入正式答案区。
- 异步子 Agent 完成后通过 `<system-reminder>` 交付，仍只会触发父 Agent 下一轮推理，
  不会把子 Agent 全文直接贴到主页面。

主页面只把 `agent_spawn / wait_async_results / task_output / task_list` 标成 `subagent`
关键节点，以低亮度提示“正在调度/等待/已返回”，不转发子 Agent 的完整结果正文。
