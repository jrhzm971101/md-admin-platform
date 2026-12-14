# 2026-12-05 权限相关页面验收用例

## 1. 验收入口

| 平台 | 地址 |
|---|---|
| 统一门户 | `http://localhost:5274/` |
| Personnel 用户与角色 | `http://localhost:5274/personnel/users` |
| Personnel 角色管理 | `http://localhost:5274/personnel/roles` |
| Personnel 权限目录 | `http://localhost:5274/personnel/permissions` |
| Agent 用户 | `http://localhost:5274/agent/users` |
| Agent 角色 | `http://localhost:5274/agent/roles` |
| Agent 权限规则 | `http://localhost:5274/agent/permission-rules` |
| Agent 工具审批 | `http://localhost:5274/agent/tool-approvals` |

管理员初始账号：`admin / admin123`。

## 2. 测试账号矩阵

建议在 Personnel 页面创建以下账号。用户名必须唯一，初始密码至少 8 位。

| 账号 | Agent 平台角色 | 建议权限 | 数据角色 | 用途 |
|---|---|---|---|---|
| `qa_agent_use` | `QA_AGENT_USE` | `agent:use` | 可选 | 验证最小平台权限 |
| `qa_agent_reader` | `QA_AGENT_MEMBER_READER` | `agent:use`、`access:member:read` | 可选 | 验证只读用户菜单 |
| `qa_agent_ops` | `QA_AGENT_OPS` | `agent:use`、`access:member:read`、`access:role:manage`、`access:resource_grant:manage`、`permission_rule:manage`、`approval:review` | 管理员数据角色 | 验证完整管理能力 |
| `qa_agent_approver` | `QA_AGENT_APPROVER` | `agent:use`、`approval:review` | 可选 | 验证管理员审批 |
| `qa_no_agent` | 不加入 Agent 平台 | 无 | 无 | 验证平台准入 |

平台角色由 Personnel 维护；数据角色由 Agent 的“角色”页维护。

## 3. 公共测试数据

以管理员身份准备：

1. Agent A：绑定 Prompt、模型、至少一个 Tool、Skill、ToolGroup、SubAgent。
2. Agent B：只用于验证不可见与不可访问。
3. Prompt A、Tool A、ToolGroup A。
4. 两个数据角色：
   - `QA_AGENT_A_ONLY`：仅绑定 Agent A。
   - `QA_AGENT_A_FULL`：绑定 Agent A 及其全部依赖资源。
5. 一个安全的测试工具，建议使用只读 Git 工具或专用测试工具，避免验收时修改真实资源。

## 4. 平台准入

| ID | 场景 | 操作步骤 | 预期结果 |
|---|---|---|---|
| AUTH-01 | 未登录 | 清除浏览器 localStorage 后打开门户 | 跳转登录页；不能进入 Agent 页面 |
| AUTH-02 | 非 Agent 成员 | 使用 `qa_no_agent` 登录门户 | 能看到门户；Agent 平台卡片显示未授权或不可进入 |
| AUTH-03 | 直接访问无权限平台 | `qa_no_agent` 登录后手动访问 `/agent/` | 页面即使被打开，Agent API 返回 403，不显示真实业务数据 |
| AUTH-04 | 缺失 Token | DevTools 请求 `/agent-platform/api/agents`，不携带 Authorization | Gateway 返回 401 |
| AUTH-05 | 有效平台身份 | 将 `QA_AGENT_USE` 分配给 `qa_agent_use` 后重新登录 | 能进入 Agent 平台 |

## 5. 菜单权限

| ID | 权限组合 | 操作 | 预期菜单 |
|---|---|---|---|
| MENU-01 | 仅 `agent:use` | 登录 Agent 平台 | 基础菜单可见；“平台管理”组不显示 |
| MENU-02 | `access:member:read` | 刷新或重新登录 | 显示“用户”，不显示“角色/权限规则” |
| MENU-03 | `access:role:manage` | 刷新或重新登录 | 显示“用户”和“角色” |
| MENU-04 | `permission_rule:manage` | 刷新或重新登录 | 显示“权限规则” |
| MENU-05 | `approval:review` | 刷新或重新登录 | 显示“工具审批” |
| MENU-06 | SUPER_ADMIN | 使用 `admin` 登录 | 平台管理四个菜单全部显示 |
| MENU-07 | 无审批权限 | `qa_agent_use` 手动访问 `/agent/tool-approvals` | 页面不应产生有效审批数据；接口返回 403 |

注意：菜单隐藏只影响体验，最终权限必须以 API 403 为准。

## 6. Personnel 平台角色

| ID | 场景 | 操作步骤 | 预期结果 |
|---|---|---|---|
| IAM-01 | 创建 Agent 平台权限 | Personnel 切换到 Agent 平台，在“权限目录”创建测试权限码 | 权限出现在 Agent 平台权限目录 |
| IAM-02 | 创建平台角色 | Personnel 新建 Agent 平台角色并勾选权限 | 新角色绑定所选权限 |
| IAM-03 | 分配平台角色 | 在“用户与成员”选择用户，加入 Agent 平台并勾选角色 | 用户重新登录后获得对应菜单和 API 能力 |
| IAM-04 | 修改角色权限 | 修改角色权限组合并保存 | 用户权限版本递增；旧 Token 最终失效，重新登录后菜单变化 |
| IAM-05 | 移除平台成员 | 移除用户的 Agent 平台成员资格 | 重新登录后不能进入 Agent 平台 |
| IAM-06 | 删除被使用角色 | 删除仍绑定用户的角色 | 删除被阻止并显示原因 |

## 7. Agent 平台角色

| ID | 场景 | 操作步骤 | 预期结果 |
|---|---|---|---|
| ROLE-01 | 平台角色只读 | 打开 Agent“角色”，切换“平台角色” | 可查看角色与权限码，不提供编辑 |
| ROLE-02 | 新建数据角色 | 切换“数据角色”，新建 `QA_AGENT_A_ONLY` | 保存成功，列表显示角色 |
| ROLE-03 | 绑定资源 | 编辑数据角色，勾选 Agent A | 保存后“资源范围”显示 Agent A |
| ROLE-04 | 绑定用户 | 在“绑定用户”选择对应 Agent 平台用户 | 用户获得该数据角色 |
| ROLE-05 | 删除数据角色 | 删除 `QA_AGENT_A_ONLY` | 角色删除成功；已授权用户重新登录后仍可查看资源，但失去对应资源的使用/修改授权 |

## 8. 资源共享读取与数据使用授权

| ID | 场景 | 操作步骤 | 预期结果 |
|---|---|---|---|
| DATA-01 | 资源列表共享 | 用户仅拥有 `QA_AGENT_A_ONLY`，打开 Agents 列表 | Agent A、Agent B 均可见，不再按创建人过滤 |
| DATA-02 | 资源详情共享 | 手动打开未授权的 Agent B 详情 | 详情可读，不使用数据角色阻断读取 |
| DATA-03 | 创建人权限 | 用户创建自己的 Agent | 不需要额外数据角色授权即可修改自己的 Agent |
| DATA-04 | Tool 目录共享 | 普通用户打开工具目录 | 未授权的代码扫描 Tool 也可查看 |
| DATA-05 | Tool 使用授权 | 数据角色显式绑定 Tool A | Tool A 可被包含它的 Agent 调用；未绑定 Tool 不可使用 |
| DATA-06 | Agent 依赖不完整 | 只授予 Agent A，不授予 Prompt/模型/Tool 等依赖 | 调用 Agent A 返回 403 和缺失资源提示 |
| DATA-07 | Agent 依赖完整 | 使用 `QA_AGENT_A_FULL` 授权全部依赖 | Agent A 可以进入对话 |
| DATA-08 | SubAgent 递归检查 | 只授予父 Agent，不授予 SubAgent | 调用父 Agent 被拒绝 |
| DATA-09 | SubAgent 完整授权 | 同时授予父 Agent、SubAgent 及其依赖 | 调用成功 |
| DATA-10 | 管理员全量权限 | 使用全局 ADMIN、SUPER_ADMIN 或具备 `agent:manage` 的账号 | 不依赖数据角色即可读写和使用全部资源 |

## 9. 权限规则

规则优先级：

```text
DENY > ASK > Tool.checkPermissions > ALLOW > PermissionMode
```

| ID | 场景 | 操作步骤 | 预期结果 |
|---|---|---|---|
| RULE-01 | 新建 ALLOW 规则 | 目标 Tool A，行为“允许”，启用并保存 | 列表中显示 ALLOW、目标和“所有调用” |
| RULE-02 | ALLOW 执行 | 用户调用包含 Tool A 的 Agent | 工具直接执行，不弹确认 |
| RULE-03 | 新建 ASK 规则 | 将 Tool A 改成 ASK | 规则列表显示“需要确认” |
| RULE-04 | ASK 挂起 | 用户执行 Tool A | 对话页显示“工具调用需要确认”，本轮进入等待状态 |
| RULE-05 | 本人确认 ASK | Tool A 的 approvalMode 设为 SELF | 申请人可在对话页允许或拒绝 |
| RULE-06 | 管理员 ASK | 危险数据删除的 approvalMode 设为 ADMIN | 对话页不允许申请人自行确认，只提示等待管理员 |
| RULE-07 | 管理员处理 | 具备 approval:review 的用户打开工具审批 | 能看到 ADMIN 工单并恢复原会话执行 |
| RULE-08 | 自助工单隔离 | 普通 SELF 工单挂起 | 管理员审批列表不展示该工单 |
| RULE-05 | 新建 DENY 规则 | 将 Tool A 改成 DENY | 用户调用时被拒绝，不出现确认请求 |
| RULE-06 | 停用规则 | 关闭规则状态后重新调用 | 规则不再生效 |
| RULE-07 | 参数匹配 | 为规则填写 `ruleContent`，分别使用命中/不命中的工具参数 | 只有命中参数时应用该规则 |
| RULE-08 | ToolGroup 规则 | 对 ToolGroup A 创建规则 | 规则展开到组内未被 Agent 直接绑定的工具 |
| RULE-09 | 直接工具优先 | 同一 Tool 同时属于 ToolGroup 且被 Agent 直接绑定 | 使用直接工具绑定语义，组规则不重复覆盖 |
| RULE-10 | 运行期权限预览 | 打开 Agent 详情 →“运行期权限” | 显示权限模式、有效工具、命中规则和来源 |
| RULE-11 | 规则热更新 | 修改规则后不重启服务，重新调用 Agent | 新规则按预期生效 |

## 10. 用户确认与管理员审批

| ID | 场景 | 操作步骤 | 预期结果 |
|---|---|---|---|
| APPR-01 | 用户自行允许 | ASK 规则命中后，由发起用户在对话页选择“允许” | 工具执行，该轮对话继续 |
| APPR-02 | 用户自行拒绝 | 发起用户选择“拒绝” | 工具不执行，Agent 收到拒绝结果并继续回答 |
| APPR-03 | 始终允许 | 发起用户选择“始终允许” | 当前确认流允许该工具，并按运行期规则处理后续调用 |
| APPR-04 | 管理员看到待审批 | 保持用户请求挂起，管理员打开“工具审批” | 能看到 Agent、申请人、会话、工具和过期时间 |
| APPR-05 | 管理员全部允许 | 管理员打开审批详情，选择“全部允许”并提交 | 工具恢复执行，审批列表移除该请求 |
| APPR-06 | 管理员全部拒绝 | 管理员选择“全部拒绝” | 工具不执行，Agent 收到拒绝结果 |
| APPR-07 | 原身份恢复 | 管理员审批后检查执行记录 | 仍使用原申请用户和原 sessionId，不能切换到管理员身份 |
| APPR-08 | 无审批权限 | `qa_agent_use` 访问工具审批页 | 菜单隐藏且 API 返回 403 |
| APPR-09 | 审批过期 | ASK 请求保持超过 10 分钟 | 请求过期，原确认不能继续提交 |

## 11. Token 和权限变更

| ID | 场景 | 操作步骤 | 预期结果 |
|---|---|---|---|
| TOKEN-01 | 无 Token | 直接请求受保护 API | 401 |
| TOKEN-02 | 权限不足 | 携带 `qa_agent_use` Token 请求管理 API | 403，并包含权限不足信息 |
| TOKEN-03 | 修改权限后旧 Token | 删除用户某个平台权限，等待 10-15 秒再请求 | 旧 Token 失效，提示重新登录 |
| TOKEN-04 | 重新登录后生效 | 退出并重新登录 | 新 Token 的菜单和 API 权限符合最新角色配置 |
| TOKEN-05 | 跨平台隔离 | Data 平台用户尝试访问 Agent API | Gateway 返回 403 |
| TOKEN-06 | 退出登录 | 门户退出后使用原 Token 请求 API | Token 已作废，返回 401 |

## 12. 推荐验收顺序

1. AUTH-01 ～ AUTH-05
2. MENU-01 ～ MENU-07
3. IAM-01 ～ IAM-06
4. ROLE-01 ～ ROLE-05
5. DATA-01 ～ DATA-09
6. RULE-01 ～ RULE-11
7. APPR-01 ～ APPR-09
8. TOKEN-01 ～ TOKEN-06

## 13. 验收记录模板

| 用例 ID | 结果 | 实际现象 | 截图/备注 |
|---|---|---|---|
| AUTH-01 | 待测 |  |  |
| MENU-01 | 待测 |  |  |
| DATA-01 | 待测 |  |  |
| RULE-03 | 待测 |  |  |
| APPR-05 | 待测 |  |  |
| TOKEN-03 | 待测 |  |  |

## 14. 清理

验收结束后删除：

- 测试用户与平台成员关系；
- `QA_AGENT_*` 平台角色；
- `QA_AGENT_A_*` 数据角色；
- 测试权限规则；
- 测试 Agent、Prompt、ToolGroup 和临时绑定关系。

不要删除 `admin` 或内置角色。
