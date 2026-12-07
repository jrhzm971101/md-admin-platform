# 上下文管理 Step 6：发布收口与数据库迁移

> 日期：2026-12-04
> 目标：完成上下文管理最后一步的兼容性、数据库迁移、测试基线与上线操作说明。

## 1. 最终配置矩阵

### REACT

| 模式 | 上下文守卫 | 旧消息 | 长期记忆 |
| --- | --- | --- | --- |
| `OFF` | 不挂载 | 由框架/模型窗口处理 | 不沉淀 |
| `DEFAULT` | 挂载，80% 模型窗口或 80K 兜底 | 工具结果优先裁剪，旧轮次删除 | 不沉淀 |
| `CUSTOM` | 挂载，使用显式预算 | 同上 | 不沉淀 |

### HARNESS

| 模式 | 压缩与驱逐 | 记忆 Flush |
| --- | --- | --- |
| `DEFAULT` | 官方默认 | 10 分钟节流 |
| `CUSTOM` | 显式配置或官方默认 | 显式配置或框架默认 |
| `OFF` | 禁止保存；旧快照回落 `DEFAULT` | 同左 |

## 2. 数据库迁移结果

本次已在目标库执行以下脚本：

1. `runtime-execution-schema-2026-12-04.sql`
2. `runtime-confirmation-schema-2026-12-04.sql`
3. `context-policy-config-upgrade-2026-12-04.sql`

执行后确认：

- `md_agent_run_execution` 表存在；
- `md_agent_confirmation` 表存在；
- `md_agent_runtime.context_policy_mode` 存在，默认 `DEFAULT`；
- `md_agent_runtime.auxiliary_model_ref` 存在；
- `md_agent_memory.memory_flush_mode` 存在，默认 `THROTTLED`；
- `md_agent_memory.memory_flush_interval_ms` 存在。

新增列均为增量字段，不要求清理旧数据。存量 Runtime 自动得到 `DEFAULT`，
存量 Memory 自动得到 `THROTTLED`。

## 3. 兼容与回滚

- 旧版本 Agent 快照缺少新字段时，Resolver 使用 `DEFAULT`。
- 旧 `flush_trigger` 仍优先于简化 Flush 字段。
- 旧版 JSON 配置列保留，不在页面展示；需要时可从快照/接口恢复。
- 应用回滚不需要删除新增表或列，这些结构对旧版本代码保持无害。
- 不建议通过 `DROP COLUMN` 回滚，因为会丢失策略配置。

## 4. 实际操作前

数据库迁移已经完成。要让新功能生效，还需要：

1. 停止当前运行的后端 JAR；
2. 重新构建或部署最新 `md-agent-bootstrap`；
3. 启动后端；
4. 部署最新 Agent 控制台前端；
5. 打开 Agent 详情的“运行时”和“上下文与记忆”页验证配置；
6. 发起一次 REACT/HARNESS 对话，在执行链路详情查看上下文指标。

当前正在运行的 `md-iam`、`md-agent-bootstrap` 等 JAR 会锁住 `target` 下的同名文件，
因此 Maven `clean` 前必须先停止对应服务。

## 5. 验收结果

- 后端模块编译通过；
- 上下文策略、守卫、Trace、事件翻译测试通过；
- REACT 200 轮上下文仍在硬预算内；
- 前端类型检查通过；
- Trace adapter 与后端契约测试通过；
- 全量前端测试通过；
- 路由与高级配置弹窗冒烟通过；
- 目标数据库结构核验通过。
