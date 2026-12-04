# 上下文管理 Step 3：统一生效策略解析

> 日期：2026-12-04
> 前置：普通 REACT 上下文守卫、简化数据库与配置模型
> 目标：Builder 只消费最终策略，不再自行分散判断默认值和优先级。

## 1. 解决的问题

Step 2 已经增加简化字段，但生效判断仍散落在多个位置：

- Builder 自己判断 REACT 是否挂守卫；
- Resolver 提前把辅助模型写进压缩 / 记忆模型字段；
- Builder 自己判断是否生成压缩、记忆和驱逐配置；
- 显式 Flush 与简化 Flush 的优先级也在 Builder 内实现；
- 非法上下文预算和 Flush 间隔只能在运行时表现为异常或静默回退。

Step 3 把这些规则集中到 `ContextPolicyResolver`，输出不可变的
`EffectiveContextPolicy`。

## 2. 生效策略

统一解析结果包含：

| 字段 | 含义 |
| --- | --- |
| `reactGuardEnabled` | 是否挂载 `ReactContextGuardMiddleware` |
| `maxContextTokens` | 有效上下文预算；非正值回落为模型窗口默认预算 |
| `compactionDisabled` | 是否显式关闭 HARNESS 压缩 |
| `compactionConfigured` | 是否生成压缩配置 |
| `memoryConfigured` | 是否生成记忆配置 |
| `memoryFlush` | 最终的 `ALWAYS / NEVER / THROTTLED` 策略 |
| `evictionDisabled` | 是否显式关闭工具结果驱逐 |
| `evictionConfigured` | 是否生成工具结果驱逐配置 |
| `compactionModelRef` | 最终压缩模型 |
| `memoryModelRef` | 最终记忆模型 |

Builder 不再重复判断上述字段。

## 3. 优先级

上下文预算：

```text
显式 max_context_tokens（必须 > 0）
  -> 模型窗口的 80%
  -> 80K 平台兜底
```

压缩 / 记忆模型：

```text
功能专属模型
  -> auxiliary_model_ref
  -> 主模型
```

记忆 Flush：

```text
显式 flush_trigger
  -> memory_flush_mode
  -> 框架默认
```

其中简化模式映射保持 Step 2 的约定：

```text
ALWAYS          -> always()
THROTTLED       -> throttled(interval，空值默认 10 分钟)
COMPACTION_ONLY -> never()
```

## 4. 保存前校验

控制面新增交叉字段校验：

- `max_context_tokens` 必须大于 0；
- `memory_flush_interval_ms` 必须大于 0；
- `memory_flush_interval_ms` 只允许与 `THROTTLED` 一起使用；
- 模式枚举仍保持大小写不敏感。

历史脏数据不阻断启动：Builder 侧会把非正的上下文预算视为未配置，
由中间件回落到模型窗口或 80K 默认值。

## 5. HARNESS 没有 Memory 行

新建 HARNESS 时直接写入一份默认 Memory 行：

- 压缩和工具结果驱逐保持框架默认；
- `memory_flush_mode=THROTTLED`；
- 间隔为空，即 10 分钟。

存量 HARNESS 没有 Memory 行时，“上下文与记忆”页面显示“启用默认配置”入口，
不会出现页面空白，也不需要手工写 SQL。

## 6. 代码边界

| 文件 | 职责 |
| --- | --- |
| `ContextPolicyResolver` | 唯一的默认值与优先级解析 |
| `AgentDefinitionResolver` | 只负责实体字段到 typed 字段的原样映射 |
| `ConfigurableAgentBuilder` | 把最终策略翻译为 AgentScope 配置 |
| `ControlPlaneValidator` | 保存前拒绝非法组合 |
| `lib/harnessMemory.ts` | 前端创建合法默认 Memory 行 |

## 7. 当前边界

本步仍不改变 HARNESS `OFF / DEFAULT / CUSTOM` 的最终行为语义，
只是把该行为未来需要依赖的解析入口集中起来。HARNESS 的完整装配收口属于 Step 4。

## 8. 验证

- 后端模块编译通过；
- `ContextPolicyResolverTest` 覆盖 REACT 守卫开关、预算回落、模型回退、
  三种 Flush 模式和关闭开关优先级；
- Resolver 测试确认辅助模型不再提前写入 AgentDefinition；
- Validator 测试覆盖上下文预算、Flush 间隔和模式组合；
- 前端 TypeScript 检查与 83 条路由冒烟测试通过。
