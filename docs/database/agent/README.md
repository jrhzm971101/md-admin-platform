# 数据库脚本

> Current SQL files live in
> `agent-platform/md-agent-bootstrap/src/main/resources/db/`.
> Commands below are written to run from the repository root.

## 文件

| 文件 | 用途 |
| --- | --- |
| `init.sql` | 全新环境初始化：48 张业务表 + 运行时数据库 |
| `runtime-execution-schema-2026-12-04.sql` | 既有库补建运行执行状态机与租约表；可重复执行 |
| `runtime-confirmation-schema-2026-12-04.sql` | 既有库补建待审批工具调用工单表；可重复执行 |
| `context-policy-config-upgrade-2026-12-04.sql` | 既有库补充上下文策略、辅助模型和简化记忆 Flush 字段；增量 DDL，不幂等 |
| `trace-outcome-upgrade-2026-12-06.sql` | 既有链路表补充稳定错误码；历史 DONE / ERROR 由应用兼容读取，增量 DDL，不幂等 |
| `workspace-config-schema-2026-12-06.sql` | 可维护工作区配置的 revision、当前指针和版本审计表；可重复执行 |
| `schedule-schema-2026-12-07.sql` | 定时任务定义和运行记录；可重复执行 |
| `quartz-schema-2026-12-07.sql` | Quartz JDBC Cluster 所需表；生产环境首次部署执行一次 |
| `analytics-schema-2026-12-09.sql` | 模型/工具用量事实、模型配额和平台审计；可重复执行 |
| `chat-artifact-schema-2026-12-15.sql` | 对话输出文件元数据、Turn 消息绑定和主体额度，同时为确认工单补 `turn_id`；可重复执行 |
| `chat-session-title-schema-2026-12-18.sql` | 对话会话的可读名称、异步生成状态和人工重命名来源；可重复执行 |
| `chat-message-archive-schema-2026-12-18.sql` | 独立于可变 AgentState.context 的追加式用户/最终回答归档；可重复执行 |
| `seed.example.sql` | 可选种子数据：默认模型 + 示例渠道（含占位符） |

## 初始化步骤

```bash
# 1. 创建业务库（库名可自定义）
mysql -h <host> -P <port> -u <user> -p \
  -e "CREATE DATABASE IF NOT EXISTS \`md-agent-platform\` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"

# 2. 建表
mysql -h <host> -P <port> -u <user> -p md-agent-platform \
  < agent-platform/md-agent-bootstrap/src/main/resources/db/init.sql

# 3. 可选：写入默认模型与示例渠道，执行前替换 REPLACE_WITH_*
mysql -h <host> -P <port> -u <user> -p md-agent-platform \
  < agent-platform/md-agent-bootstrap/src/main/resources/db/seed.example.sql
```

## 表清单

| 域 | 表 |
| --- | --- |
| 控制面（11） | `md_agent` `md_agent_ref` `md_agent_runtime` `md_agent_memory` `md_agent_workspace` `md_agent_sub_agent` `md_prompt` `md_mcp_server` `md_skill_meta` `md_resource_version` `md_model` |
| 渠道（3） | `md_channel` `md_channel_binding` `md_gateway` |
| 链路（2） | `md_agent_run` `md_agent_run_event` |
| 运行时（1） | `md_agent_run_execution` |
| 审批（1） | `md_agent_confirmation` |
| 工作流（4） | `md_workflow` `md_workflow_node_ref` `md_workflow_run` `md_workflow_run_node` |
| 环境（6） | `md_environment` `md_env_group` `md_env_group_key` `md_env_group_instance` `md_env_instance_config` `md_env_instance_binding` |
| 工作区配置（3） | `md_workspace_config_catalog` `md_workspace_config_file` `md_workspace_config_version` |
| 定时任务（2） | `md_agent_schedule` `md_agent_schedule_run` |
| 运营分析（4） | `md_model_call_fact` `md_tool_call_fact` `md_audit_log` `md_model_quota` |
| 对话文件（3） | `md_chat_turn_message` `md_chat_artifact` `md_chat_artifact_quota` |
| 会话标题（1） | `md_chat_session_meta` |
| 对话归档（2） | `md_chat_archive_turn` `md_chat_archive_message` |

## 由框架自动建表

以下库只需存在，表结构由 AgentScope 在首次使用时创建，`init.sql` 末尾只预创建库：

| 库 | 用途 | 配置项 |
| --- | --- | --- |
| `agentscope` | 技能内容表（`MysqlSkillRepository`） | `agent-platform.control-plane-skill-database` |
| `md_agent_state` | 会话状态表（`MysqlAgentStateStore`） | `agent-platform.state-store-database` |

工作区文件不再写入 MySQL；本地模式使用宿主机文件系统，Sandbox 模式使用 Sandbox + TOS 快照。

## 约定

- 所有 JSON 列在实体上必须配 `@TableName(autoResultMap = true)` + `JacksonTypeHandler`，否则会出现「写得进去、读回来是 null」。
- `TINYINT(1)` 开关是三态：`NULL` = 未设置，`0` = 显式关闭，`1` = 显式开启。
- 不使用外键与级联删除，引用完整性由应用层校验。
- 时间统一使用 `BIGINT` 存 epoch millis，不引入时区换算。
- 历史增量脚本已归档到 `docs/agent/archive/db-migrations/`，只用于既有库升级；全新库只执行 `init.sql`。

## 版本化迁移

后续结构变更统一放到
`agent-platform/md-agent-bootstrap/src/main/resources/db/migrations/`，文件名以递增版本号开头，
例如 `2026122501__trace_event_meta.sql`。执行器为 `deploy/ops/db-migrate.sh`：

```bash
MYSQL_HOST=... MYSQL_PORT=3306 MYSQL_USERNAME=... MYSQL_PASSWORD=... \
  MD_MIGRATIONS_DIR=.../db/migrations \
  MD_DB_BASELINE=2026122501 \
  bash deploy/ops/db-migrate.sh
```

已有库首次接入时，`MD_DB_BASELINE` 填写当前已经完成的最高版本，执行器会登记基线并跳过更早脚本；
之后只执行版本号更大的迁移，并校验已执行脚本的 checksum。全新环境先执行 `init.sql`，再以同一基线初始化。
