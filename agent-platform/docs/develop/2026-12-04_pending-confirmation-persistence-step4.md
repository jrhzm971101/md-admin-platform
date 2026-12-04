# 待审批调用持久化 Step 4

> 日期：2026-12-04
> 范围：工具审批工单、工具参数快照、跨副本一次性消费、过期清理
> 前置：工具调用确认交互与运行执行协调

## 1. 解决的问题

改造前待审批调用保存在进程内 `ConcurrentHashMap`：

- 服务重启后工单丢失；
- 请求落到另一副本时审批中心看不到；
- 同一工单被两个副本同时审批时，只能依靠单 JVM 的 `remove` 保证一次消费；
- 审批完成后无法回答“谁在什么时候以什么方式处理了哪次工具调用”。

改造后工单保存在 `md_agent_confirmation`，具备以下性质：

- 跨副本可见；
- 重启后可恢复；
- 原始工具参数不可被前端篡改；
- 条件更新保证同一工单只能消费一次；
- 保留申请人、runId、消费人、消费时间和消费模式。

## 2. 数据模型

```mermaid
flowchart LR
    A[RequireUserConfirmEvent] --> B[创建 PENDING 工单]
    B --> C[保存 ToolUseBlock JSON 快照]
    C --> D{处理方式}
    D -->|用户确认| E[条件更新 USER 消费]
    D -->|审批中心| F[条件更新 APPROVAL 消费]
    D -->|超时| G[标记 EXPIRED]
    E --> H[按原 user/session 恢复执行]
    F --> H
```

核心字段：

| 字段 | 说明 |
| --- | --- |
| `confirmation_id` | 工单主键 |
| `run_id` | 产生审批调用的 run |
| `agent_name` | Agent |
| `user_id` / `session_id` | 原申请人和会话 |
| `reply_id` | 框架恢复所需的 reply id |
| `tool_calls_json` | 原始 `ToolUseBlock` 参数快照 |
| `status` | `PENDING / CONSUMED / EXPIRED` |
| `expires_at_ms` | 超时时间 |
| `consumed_by` | 消费人 |
| `consume_mode` | `USER / APPROVAL` |
| `version` | 乐观锁版本 |

## 3. 一次性消费

消费不是“先查再删”，而是：

```sql
UPDATE md_agent_confirmation
   SET status = 'CONSUMED',
       consumed_at_ms = :now,
       consumed_by = :actor,
       consume_mode = :mode,
       version = version + 1
 WHERE confirmation_id = :id
   AND status = 'PENDING'
   AND expires_at_ms >= :now
```

只有影响行数为 1 的请求可以继续恢复 Agent。其他副本会得到：

- 已消费：`确认请求已被其他请求处理`
- 已过期：`确认请求已过期，请重新发起调用`

## 4. 工具参数快照

数据库保存服务端收到的原始：

- tool call id
- tool name
- input
- content
- metadata
- state

审批请求只允许提交 `approved / denied / applyToolRule`，不能提交或修改工具参数。

## 5. 生命周期

```text
PENDING -> CONSUMED   用户确认或审批中心处理
PENDING -> EXPIRED    超过 10 分钟
CONSUMED / EXPIRED 不再参与审批列表
```

审批列表查询时会批量把超时工单标记为 `EXPIRED`，然后只返回仍有效的
`PENDING` 工单。

## 6. 改动文件

### 数据与模型

- `AgentConfirmationEntity.java`
- `PendingConfirmation.java`
- `runtime-confirmation-schema-2026-12-04.sql`
- `init.sql`
- `db/README.md`

### 存储与编解码

- `PendingConfirmationStore.java`
- `MyBatisPendingConfirmationStore.java`
- `PendingConfirmationMapper.java`
- `PendingConfirmationToolCodec.java`

### 调用链

- `ChatStreamService.java`：创建工单时写入 runId；审批从数据库取件
- `ToolApprovalController.java`：审批中心改为数据库工单语义
- `ToolApprovalView.java`：增加 runId

## 7. 数据库部署

既有环境执行：

```bash
mysql -h <host> -P <port> -u <user> -p md-agent-platform \
  < runtime-confirmation-schema-2026-12-04.sql
```

全新环境执行 `init.sql`。

## 8. 验证

新增测试覆盖：

- ToolUseBlock 的 input / metadata / state JSON 往返；
- 创建工单时保存 runId 和原始参数；
- 用户确认条件消费；
- 审批中心条件消费且不改变原申请人；
- 并发第二个消费者失败；
- session 不匹配时不消费；
- 过期工单不再可取。

`ChatStreamServiceTest` 与 `ToolApprovalControllerTest` 继续覆盖完整流程：

```text
用户发起危险调用
  -> 产生 confirm 帧
  -> 工单进入审批中心
  -> 管理员审批
  -> 以原 user / session 恢复执行
```

## 9. 当前边界

- 工具工单已持久化，但审批中心页面仍待接入独立展示；
- 当前 `pendingApprovals()` 和审批决定取件仍在 WebFlux handler 调用阻塞 JDBC；
  工单量较小时可接受，后续应统一将控制面 DB 调用卸载到 boundedElastic；
- 审批超时后的告警和自动升级尚未实现；
- 审批规则“始终允许”仍写回会话权限状态，长期授权策略仍属于权限治理阶段。
