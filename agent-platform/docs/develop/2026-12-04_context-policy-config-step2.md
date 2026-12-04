# 上下文管理 Step 2：简化数据库与配置模型

> 日期：2026-12-04
> 目标：把普通 REACT 的上下文保护和 HARNESS 的压缩/记忆配置收敛成少量稳定入口，
> 同时保留原有高级字段兼容存量数据。

## 1. 设计结论

配置只做两层：

1. 通用的「上下文保护模式」和「辅助模型」；
2. HARNESS 专用的「记忆沉淀模式」和「节流间隔」。

不新增表，也不把现有高级参数删掉。简化字段是默认入口，高级字段仍是覆盖入口。
生效优先级在第 3 步统一收口到 `ContextPolicyResolver`。

## 2. 为什么拆在两张表

`ControlPlaneValidator` 规定 REACT 不能有 `md_agent_memory` 行，因此不能把通用字段放进该表：
否则 REACT 想配置上下文保护，就必须先写一条会被校验拒绝的记忆行。

最终拆分：

| 表 | 新字段 | 适用对象 | 原因 |
| --- | --- | --- | --- |
| `md_agent_runtime` | `context_policy_mode` | REACT / HARNESS | 两条链都有运行时策略；REACT 不依赖记忆表 |
| `md_agent_runtime` | `auxiliary_model_ref` | REACT / HARNESS | 压缩、记忆归并等辅助调用的统一模型入口 |
| `md_agent_memory` | `memory_flush_mode` | HARNESS | 记忆 Flush 属于 HARNESS 记忆体系 |
| `md_agent_memory` | `memory_flush_interval_ms` | HARNESS | 只服务于 THROTTLED 模式 |

## 3. 字段语义

### 3.1 上下文保护模式

| 值 | 数据库默认 | 当前行为 |
| --- | --- | --- |
| `OFF` |  | REACT 不挂 `ReactContextGuardMiddleware` |
| `DEFAULT` | 是 | REACT 使用平台推荐守卫参数；高级字段为空时继续使用默认值 |
| `CUSTOM` |  | 保留给单个 Agent 的高级覆盖；当前 REACT 已可用 `max_context_tokens` 覆盖预算 |

存量 Runtime 行没有该值时，Resolver 统一回落为 `DEFAULT`。

### 3.2 辅助模型

`auxiliary_model_ref` 是压缩、记忆归并等 LLM 调用的统一回退模型：

```text
compaction_model_ref 非空 -> 使用它
否则 auxiliary_model_ref 非空 -> 使用它
否则框架使用主模型
```

记忆模型使用同一规则：

```text
memory_model_ref 非空 -> 使用它
否则 auxiliary_model_ref 非空 -> 使用它
否则框架使用主模型
```

因此显式功能模型永远优先，新增字段只提供更简单的统一设置方式。

### 3.3 HARNESS 记忆沉淀

| 值 | 映射到框架 |
| --- | --- |
| `ALWAYS` | `FlushTrigger.always()` |
| `THROTTLED` | `FlushTrigger.throttled(interval)`，间隔默认 10 分钟 |
| `COMPACTION_ONLY` | `FlushTrigger.never()`；压缩前是否 Flush 仍由 `flush_before_compact` 控制 |

优先级固定为：

```text
显式 flush_trigger > memory_flush_mode 简化字段 > 框架默认
```

这意味着：

- 已配置旧 `flush_trigger` 的 Agent 行为不变；
- 存量 `md_agent_memory` 行迁移后默认按 10 分钟节流；
- 想恢复每次调用都 Flush，选择 `ALWAYS`；
- 想只在压缩前 Flush，选择 `COMPACTION_ONLY`。

## 4. 代码改动

| 层 | 文件 | 改动 |
| --- | --- | --- |
| 模型 | `AgentRuntimeEntity` / `AgentMemoryEntity` | 增加四个持久化字段 |
| 装配模型 | `AgentDefinition` | 增加 typed 字段，默认 `contextPolicyMode=DEFAULT` |
| 转换 | `AgentDefinitionResolver` | 读取新字段，并实现辅助模型回退 |
| 装配 | `ConfigurableAgentBuilder` | REACT 按模式决定是否挂守卫；简化 Flush 模式映射为框架配置 |
| 校验 | `ControlPlaneValidator` | 拒绝未知模式，保留大小写不敏感兼容 |
| SQL | `init.sql` / `control-plane-schema.sql` | 全新库直接包含新列 |
| 升级 | `context-policy-config-upgrade-2026-12-04.sql` | 既有库补列 |
| 前端 | Runtime / HARNESS 编辑页 | 展示保护模式、辅助模型、记忆沉淀模式和间隔 |

## 5. 升级与验证

既有库执行：

```bash
mysql -h <host> -P <port> -u <user> -p md-agent-platform \
  < agent-platform/md-agent-bootstrap/src/main/resources/db/context-policy-config-upgrade-2026-12-04.sql
```

该脚本是增量 DDL，不幂等；重复执行会报 `Duplicate column`，不会破坏已有数据。

本步验证：

- 后端编译通过；
- Resolver 测试覆盖默认模式、辅助模型回退、显式模型优先；
- Builder 测试覆盖 `ALWAYS / THROTTLED / COMPACTION_ONLY` 和显式 `flush_trigger` 覆盖；
- Validator 测试覆盖合法与非法枚举；
- 前端 TypeScript 检查通过；
- 83 条前端路由冒烟测试通过。

## 6. 当前边界

本步只完成配置模型和 REACT 守卫开关，不改变 HARNESS 官方上下文组件的装配边界。
`contextPolicyMode=OFF` 对 HARNESS 的完整语义仍属于后续步骤。REACT/HARNESS
配置解析已在 Step 3 收口到 `ContextPolicyResolver`；当前仍不能把该字段理解为
“关闭 HARNESS 的全部压缩与记忆能力”。
