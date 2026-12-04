# 上下文管理 Step 4：HARNESS 装配语义与配置收敛

> 日期：2026-12-04
> 前置：上下文守卫、简化配置模型、统一策略解析
> 目标：明确 HARNESS 的安全默认值，同时移除前端无效或过度底层的配置入口。

## 1. HARNESS 策略语义

HARNESS 不使用 REACT 的轻量上下文守卫，而是继续使用官方压缩、记忆和工具结果驱逐体系。

| 模式 | 行为 |
| --- | --- |
| `DEFAULT` | 使用框架默认压缩/驱逐；记忆每 10 分钟节流 Flush |
| `CUSTOM` | 使用显式高级字段或简化字段；没有显式 Flush 配置时继续使用框架默认 |
| `OFF` | 不允许保存 |

HARNESS 关闭上下文保护会把长会话重新暴露给 context overflow，因此不再提供 `OFF`：

- 控制面保存时拒绝 `context-policy-mode=OFF`；
- 前端 HARNESS 下拉不显示 `OFF`；
- 旧版本快照如果仍保存了 `OFF`，装配时安全回落为 `DEFAULT` 并记录 WARN。

REACT 仍允许 `OFF`，因为它没有长期记忆，关闭的是平台额外挂载的轻量守卫。

## 2. 默认 Flush

`DEFAULT` 的 HARNESS 即使没有显式 Memory 行，也会使用：

```text
MemoryFlush.THROTTLED(10 分钟)
```

显式优先级保持不变：

```text
旧版 flush_trigger > memory_flush_mode > HARNESS DEFAULT
```

`CUSTOM` 不凭空设置 Flush。没有显式设置时，由框架决定默认行为。

## 3. 前端配置审计

本次审计了 Agent 详情页所有原始 JSON 编辑入口。

| 字段 | 是否参与装配 | 处理 |
| --- | --- | --- |
| `generate_options` | 否 | 从页面移除；模型参数由模型配置维护 |
| `model_execution_config` | 否 | 从页面移除 |
| `tool_execution_config` | 否 | 从页面移除 |
| `retrieve_config` | 否 | 从页面移除 |
| `permission` JSON | 否 | 从页面移除；实际权限由权限模式和规则表控制 |
| `reasoning_effort` | 否 | 从页面移除；模型参数由模型配置维护 |
| `long_term_memory_mode` / `long_term_memory_async` | 否 | 从页面移除 |
| `rag_mode` | 否 | 从页面移除 |
| `workspace.filesystem` | 否 | 从页面移除；文件后端由 `fs_backend` 控制 |
| `workspace.project_global_skills_dir` | 否 | 从页面移除；Skill 只从 MySQL 单源加载 |
| `workspace.disable_default_workspace_skills` | 否 | 从页面移除；HARNESS 装配时已无条件关闭工作区技能扫描 |
| `flush_trigger` | 是，兼容旧数据 | 页面不再直接编辑；存在时提示旧版覆盖并可清除 |
| `truncate_args` | 是 | 改为高级结构化表单 |
| `prune` | 是 | 改为高级结构化表单 |
| `skill_manage_config` | 是 | 改为技能管理高级表单 |
| `offload_before_compact` / `session_retention_days` | 否 | 框架 builder 当前未接线，从页面移除 |

因此页面不再展示任何原始 JSON 编辑器。数据库列暂时保留，用于旧快照和导入数据兼容，
不代表它们继续作为公开配置入口。

## 4. 页面交互

- 常规字段保留为简单下拉和数字输入；
- 参数裁剪、历史 Prune 收进“高级上下文规则”弹窗；
- `skill_manage_config` 收进“技能管理高级配置”弹窗；
- 旧版 `flush_trigger` 如果存在，页面明确提示它会覆盖简化模式，并提供清除按钮；
- 未接线字段不再出现在页面上，避免“配了但不生效”。

## 5. 代码边界

| 文件 | 改动 |
| --- | --- |
| `ContextPolicyResolver` | HARNESS `OFF` 安全回落；`DEFAULT` 注入 10 分钟 Flush |
| `ControlPlaneValidator` | 拒绝 HARNESS `OFF` |
| `AgentDetailPage` | 移除原始 JSON 与未接线字段，接入高级表单弹窗 |
| `HarnessContextAdvancedDialog` | 参数裁剪和 Prune 结构化表单 |
| `HarnessSkillManageDialog` | 技能管理配置结构化表单 |

## 6. 验证

- HARNESS `DEFAULT`、`CUSTOM`、旧 `OFF` 回落和 REACT `OFF` 均有策略测试；
- 控制面拒绝 HARNESS `OFF`；
- 前端冒烟检查 HARNESS 不显示 `OFF`、不显示原始 JSON，并保留高级表单按钮；
- 后端模块编译、前端类型检查和完整路由冒烟通过。
