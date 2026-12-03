# 2026-12-03 门户跳转与用户 CRUD 修复

## 1. 门户无法跳转 Agent

根因：本地门户 Vite 只代理 `/api` 到 IAM，没有服务 `/agent/`。
`VITE_AGENT_URL=/agent/` 会命中门户自己的 Vite History Fallback，因此无法打开 Agent 控制台。

修复：

- 本地 `.env.local` 改为 `VITE_AGENT_URL=http://127.0.0.1:5273/`。
- `.env.example` 同步本地开发示例。
- 部署 `.env.deploy` 保持同源 `/agent/` 不变，由 nginx 转发。
- 重启门户 Vite 使环境变量生效。

验证：

- 门户 `http://127.0.0.1:5274/` 返回 HTTP 200。
- Agent `http://127.0.0.1:5273/agent/` 返回 HTTP 200。
- Agent 根地址 `http://127.0.0.1:5273/` 返回 302 并跳转到 `/agent/`。
- Vite 转换后的 `platforms.ts` 中 Agent URL 为
  `http://127.0.0.1:5273/agent/`。

Agent 前端调整：

- Vite `base` 默认值从 `/` 改为 `/agent/`。
- Vue Router 继续使用 `import.meta.env.BASE_URL`，因此所有业务路由自动变为
  `/agent/agents`、`/agent/traces`、`/agent/chat/...`。
- 当前运行中的 `D:\jinran\code\agent-contro-plane` 与仓内
  `agent-platform/agent-contro-plane` 两处配置同步修改，避免版本漂移。

## 2. Personnel 用户 CRUD

创建接口本身可用，但原页面有两个问题：

- 创建弹窗内的参数/接口错误提示显示在弹窗背后，用户看不到失败原因。
- 后端没有用户删除接口，CRUD 不完整。

修复：

- `DELETE /user/users/{userId}`：
  - 校验 `user:manage`。
  - 禁止删除当前登录账号。
  - 普通 Personnel 管理员不能删除全局 ADMIN/SUPER_ADMIN。
  - 事务内清理 `user_identity`、`user_role`、`user_platform`、
    `refresh_token`、`revoked_token`、`permission_event` 和 `platform_user`。
- 前端用户表增加删除操作。
- 创建、编辑、重置密码弹窗内增加 `role="alert"` 错误提示。
- 每次打开弹窗时清理上一轮错误信息。

实际 CRUD 验证：

```text
create=0
read=found
update=0
delete=0
remains=0
```

测试用户已清理，不保留测试数据。

## 3. Personnel 接口返回 HTML

根因：Personnel 页面请求 `/user/**`、`/iam/**`，但门户 Vite 当时只代理 `/api`。
未命中的路径被 Vite History Fallback 到 `index.html`，因此响应看起来是两份 HTML 文档。

修复：

- 门户 Vite 新增 `/user`、`/iam` 到 `http://localhost:9090` 的代理。
- 重启门户开发服务器。

通过门户端口验证：

```text
/user/users                           -> application/json, code=0
/iam/roles?platform=personnel         -> application/json, code=0
/iam/permissions?platform=personnel   -> application/json, code=0
```
