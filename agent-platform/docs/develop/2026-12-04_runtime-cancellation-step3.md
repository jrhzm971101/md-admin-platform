# 运行时取消闭环 Step 3

> 日期：2026-12-04
> 范围：持久化取消请求、取消 API、owner 中断、SSE 最终状态、前端停止交互
> 前置：运行时执行协调 Step 2

## 1. 目标

用户点击停止后，平台必须：

1. 持久化 `CANCEL_REQUESTED`，不能只断开浏览器连接；
2. 由 run owner 在 5 秒内发现取消请求并调用 `interrupt(userId, sessionId)`；
3. 执行方确认退出后写入 `CANCELLED`；
4. 原对话 SSE 以 `status=CANCELLED` 收口，页面显示“已停止生成”；
5. 如果底层工具无法中断，保留 `CANCEL_REQUESTED`，不能伪装成成功取消。

## 2. 取消流程

```mermaid
sequenceDiagram
    actor U as 用户
    participant UI as ChatPage
    participant API as AgentRunController
    participant SVC as CancellationService
    participant DB as md_agent_run_execution
    participant OWNER as RunCoordinator
    participant AGENT as Agent
    participant SSE as 对话 SSE

    U->>UI: 点击停止
    UI->>UI: 状态改为 stopping / 正在停止
    UI->>API: POST /api/agents/{agentId}/runs/{runId}/cancel
    API->>SVC: cancel(agentId, runId, requester, reason)
    SVC->>DB: RUNNING/WAITING_APPROVAL -> CANCEL_REQUESTED
    API-->>UI: 202 + 当前执行状态

    loop 每 1 秒
        OWNER->>DB: 查询 status
    end
    DB-->>OWNER: CANCEL_REQUESTED
    OWNER->>AGENT: interrupt(userId, sessionId)
    AGENT-->>OWNER: 事件流终止
    OWNER->>DB: CANCEL_REQUESTED -> CANCELLED
    OWNER-->>SSE: 流结束
    SSE-->>UI: done(status=CANCELLED)
    UI->>UI: 显示“已停止生成”
```

## 3. API

### 3.1 请求停止

```http
POST /api/agents/{agentId}/runs/{runId}/cancel
Content-Type: application/json

{
  "userId": "console",
  "reason": "用户点击停止"
}
```

响应：

- `202 Accepted`：已写入 `CANCEL_REQUESTED`，等待 owner 确认退出；
- `200 OK`：run 已经终态，或此前已取消；
- `403 Forbidden`：不是该 run 的原发起人；
- `404 Not Found`：run 不存在或不属于路径中的 Agent。

`userId` 只在安全关闭的本地控制台模式下作为兜底身份；安全开启时始终使用 JWT subject。

### 3.2 查询状态

```http
GET /api/agents/{agentId}/runs/{runId}
```

返回 `AgentRunExecutionView`：

```json
{
  "runId": "...",
  "agentId": "...",
  "userId": "...",
  "sessionId": "...",
  "status": "CANCEL_REQUESTED",
  "statusReason": "用户点击停止",
  "ownerInstance": "...",
  "cancelRequestedAtMs": 0,
  "leaseExpiresAtMs": 0,
  "terminal": false,
  "cancellable": false
}
```

## 4. 服务端实现

### 4.1 持久化取消请求

`requestCancel` 只在以下状态生效：

```text
RUNNING | WAITING_APPROVAL -> CANCEL_REQUESTED
```

重复取消和终态 run 不会被重复改写。

### 4.2 Owner 发现取消

`AgentRunCoordinator` 为每个活跃 run 增加独立取消轮询：

- 默认间隔 1000ms；
- 实现限制为 100~1000ms；
- 检测到 `CANCEL_REQUESTED` 且 owner 匹配时调用框架 `interrupt(userId, sessionId)`；
- 取消回调每个 run 最多触发一次。

### 4.3 最终状态

- 正常情况下 `usingWhen` 在流终止后写终态；
- 如果流正常结束但数据库状态是 `CANCEL_REQUESTED`，写 `CANCELLED`，不写 `DONE`；
- 如果中断导致异常，也按取消请求写 `CANCELLED`，不把用户主动停止显示成系统故障；
- 如果工具长期不响应中断，状态保持 `CANCEL_REQUESTED`，等待执行方退出或租约回收。

## 5. 前端交互

- 发送期间显示“停止”；
- 点击后按钮立即变为“正在停止…”并禁用，防止重复请求；
- 取消 API 成功后继续等待原 SSE；
- 收到 `done(status=CANCELLED)` 后：
  - 保留已经生成的内容；
  - 状态改为 `cancelled`；
  - 页面显示“已停止生成”；
  - 不显示为错误；
- 如果取消请求本身失败，恢复为继续执行，并显示后端错误。

## 6. 改动文件

### 后端

| 文件 | 修改 |
| --- | --- |
| `CancelRunRequest.java` | 取消请求体 |
| `AgentRunExecutionView.java` | 前端执行状态投影 |
| `AgentRunController.java` | 取消和状态查询 API |
| `AgentRunCancellationService.java` | 身份校验、幂等取消 |
| `AgentRunControlException.java` | 404 / 403 领域错误 |
| `AgentRunExecutionMapper.java` | 写入取消请求 |
| `AgentRunExecutionStore.java` | 查询、取消、取消状态检查 |
| `AgentRunCoordinator.java` | 取消轮询与最终状态选择 |
| `ChatStreamService.java` | SSE 区分 `CANCELLED` 和 `ERROR` |
| `ChatStreamEvent.java` | 增加 `STATUS_CANCELLED` |
| `AgentPlatformProperties.java` | 增加 `run-cancel-poll-ms` |

### 前端

| 文件 | 修改 |
| --- | --- |
| `features/chat/api.ts` | 取消 API、执行状态查询 |
| `features/chat/model.ts` | `stopping` / `cancelled` 状态 |
| `features/chat/useChat.ts` | 取消请求与 SSE 收口 |
| `components/ChatComposer.vue` | “正在停止…”按钮 |
| `pages/ChatPage.vue` | 停止提示与“已停止生成” |

## 7. 验证

后端定向测试覆盖：

- 取消请求持久化为 `CANCEL_REQUESTED`；
- 重复取消幂等；
- 终态不被回写；
- owner 轮询发现取消并触发中断；
- 流结束后写 `CANCELLED` 而不是 `DONE`；
- 用户/Agent 不匹配返回 403 / 404；
- SSE 取消不显示为错误。

前端对话测试覆盖：

- 点击停止调用取消 API；
- UI 立即进入 `stopping`；
- SSE 返回 `CANCELLED` 后显示 `cancelled`；
- 已生成内容保留；
- `vue-tsc --noEmit` 通过。

## 8. 已知边界

- 1000ms 轮询保证“取消请求被 owner 发现”的控制链路在 5 秒目标内；
- 模型或工具如果处于不可中断的阻塞调用，框架只能在下一次安全点响应 interrupt；
- 这种情况不会伪装成 `CANCELLED`，而是保持 `CANCEL_REQUESTED`，便于后续告警和排查；
- 真正的强制终止需要执行隔离阶段提供 sandbox / process kill 能力。
