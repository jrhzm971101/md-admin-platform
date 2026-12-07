# 开发文档索引

> 项目唯一总入口：[根级文档中心](../../../docs/README.md)
> Agent 专题导航：[Agent 平台文档导航](../../../docs/agent-platform.md)

> 按时间顺序整理。文件名前缀为 `YYYY-MM-DD`，目录内排序即时间线。
> 跨阶段的整体演进见 [../TIMELINE.md](../TIMELINE.md)。

## 2026-09-20 ~ 09-21 · 观测与控制面

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 09-20 | [`2026-09-20_runtime-trace-observability.md`](2026-09-20_runtime-trace-observability.md) | 运行链路观测 Step 1：模型与前端联调 |
| 09-21 | [`2026-09-21_control-plane-metadata.md`](2026-09-21_control-plane-metadata.md) | Agent / Prompt / Skill / MCP 迁入 MySQL |
| 09-21 | [`2026-09-21_trace-persistence-and-runid.md`](2026-09-21_trace-persistence-and-runid.md) | 观测 Step 2：落库与 runId 改造 |
| 09-21 | [`2026-09-21_trace-sse-live-stream.md`](2026-09-21_trace-sse-live-stream.md) | 观测 Step 3：SSE 实时事件流 |
| 09-21 | [`2026-09-21_chat-page-and-sse.md`](2026-09-21_chat-page-and-sse.md) | 页面对话的流式链路 |
| 09-21 | [`2026-09-21_controller-consolidation.md`](2026-09-21_controller-consolidation.md) | Controller 收口到 bootstrap |

## 2026-09-22 · 渠道、状态与前端治理

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 09-22 | [`2026-09-22_channel-and-gateway-control-plane.md`](2026-09-22_channel-and-gateway-control-plane.md) | Channel / Gateway 迁入 MySQL |
| 09-22 | [`2026-09-22_state-store-refactor.md`](2026-09-22_state-store-refactor.md) | 会话状态收敛到独立状态库 |
| 09-22 | [`2026-09-22_step3-6-assembly-import-api-frontend.md`](2026-09-22_step3-6-assembly-import-api-frontend.md) | 装配换源、导入器、控制面接口与前端 |
| 09-22 | [`2026-09-22_agent-page-split-and-type-immutability.md`](2026-09-22_agent-page-split-and-type-immutability.md) | Agent 页面拆分与类型不可变 |
| 09-22 | [`2026-09-22_frontend-runtime-bugs-and-route-smoke.md`](2026-09-22_frontend-runtime-bugs-and-route-smoke.md) | 前端缺陷复盘与全路由冒烟 |
| 09-22 | [`2026-09-22_architecture-overview.md`](2026-09-22_architecture-overview.md) | 第一版架构总览 |

## 2026-09-23 · 平台能力补全

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 09-23 | [`2026-09-23_control-plane-model-and-overview.md`](2026-09-23_control-plane-model-and-overview.md) | 模型进入控制面 + 概览页 |
| 09-23 | [`2026-09-23_environment-catalog.md`](2026-09-23_environment-catalog.md) | 环境目录六表（后续在 11 月实例化） |
| 09-23 | [`2026-09-23_harness-workspace-to-mysql.md`](2026-09-23_harness-workspace-to-mysql.md) | Harness 工作区数据进入 MySQL |
| 09-23 | [`2026-09-23_session-management.md`](2026-09-23_session-management.md) | 会话记录按 user / session 聚合 |
| 09-23 | [`2026-09-23_workflow-design.md`](2026-09-23_workflow-design.md) | 工作流 DAG 第一批能力 |

## 2026-09-24 · 稳定性与体验修复

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 09-24 | [`2026-09-24_error-response-bodies.md`](2026-09-24_error-response-bodies.md) | 资源不存在统一返回可读错误体 |
| 09-24 | [`2026-09-24_mcp-not-registered-on-event-loop.md`](2026-09-24_mcp-not-registered-on-event-loop.md) | 页面发布后 MCP 工具丢失 |
| 09-24 | [`2026-09-24_workflow-designer-empty-from-cache.md`](2026-09-24_workflow-designer-empty-from-cache.md) | 工作流详情从缓存进入时空白 |
| 09-24 | [`2026-09-24_workflow-run-entry.md`](2026-09-24_workflow-run-entry.md) | 工作流运行入口与弹窗判断 |

## 2026-09-28 · 子 Agent 与交付预检

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 09-28 | [`2026-09-28_subagent-events-step5.md`](2026-09-28_subagent-events-step5.md) | 子 Agent 派发独立事件 + 缺陷修复 |
| 09-28 | [`2026-09-28_subagent-sync-async-step6.md`](2026-09-28_subagent-sync-async-step6.md) | 子 Agent 同步 / 异步可控可观测 |
| 09-28 | [`2026-09-28_timesheet-audit-skill-v3.md`](2026-09-28_timesheet-audit-skill-v3.md) | 工时审计技能 v3 |
| 09-28 | [`2026-09-28_timesheet-audit-skill-v4.md`](2026-09-28_timesheet-audit-skill-v4.md) | 工时审计技能 v4：收紧取数纪律 |
| 09-28 | [`2026-09-28_new-server-schema-diff.md`](2026-09-28_new-server-schema-diff.md) | 新服务器库与本机库结构核查 |

## 2026-09-29 ~ 09-30 · 平台化收口

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 09-29 | [`2026-09-29_channel-route-table-hot-reload.md`](2026-09-29_channel-route-table-hot-reload.md) | 渠道热生效补齐路由表刷新 |
| 09-29 | [`2026-09-29_nacos-ai-removal.md`](2026-09-29_nacos-ai-removal.md) | 彻底移除 Nacos 元数据来源 |
| 09-30 | [`2026-09-30_platform-switch-portal-and-chat-history.md`](2026-09-30_platform-switch-portal-and-chat-history.md) | 统一门户与对话历史 |
| 09-30 | [`2026-09-30_workspace-storage-inventory.md`](2026-09-30_workspace-storage-inventory.md) | 工作区存储清点 |

## 2026-12-03 · Agent 域授权

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 12-03 | [`2026-12-03_agent-tool-permission-code-change-log.md`](2026-12-03_agent-tool-permission-code-change-log.md) | Agent 工具组、权限规则、运行期权限与确认审批开发日志 |
| 12-03 | [`../../../.docs/develop/2026-12-03-agent-platform-management.md`](../../../.docs/develop/2026-12-03-agent-platform-management.md) | Agent 平台用户、角色、权限、工具审批与管理菜单 |
| 12-03 | [`../../../.docs/develop/2026-12-03-agent-data-role-and-api-authorization.md`](../../../.docs/develop/2026-12-03-agent-data-role-and-api-authorization.md) | 平台角色/数据角色双层模型、资源授权与 API 校验 |

## 2026-12-04 · 运行时可靠

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 12-04 | [`2026-12-04_runtime-run-coordination-step2.md`](2026-12-04_runtime-run-coordination-step2.md) | 同会话串行化、owner 租约、心跳与异常/取消收尾 |
| 12-04 | [`2026-12-04_runtime-cancellation-step3.md`](2026-12-04_runtime-cancellation-step3.md) | 持久化取消、owner 中断、SSE 与前端停止按钮 |
| 12-04 | [`2026-12-04_pending-confirmation-persistence-step4.md`](2026-12-04_pending-confirmation-persistence-step4.md) | 待审批工具调用工单、跨副本一次性消费与参数快照 |
| 12-04 | [`2026-12-04_react-context-guard-middleware.md`](2026-12-04_react-context-guard-middleware.md) | 普通 REACT 上下文硬上界：工具结果裁剪、轮次删除与 overflow 重试 |
| 12-04 | [`2026-12-04_context-policy-config-step2.md`](2026-12-04_context-policy-config-step2.md) | 上下文管理 Step 2：简化数据库字段、辅助模型回退与记忆 Flush 配置 |
| 12-04 | [`2026-12-04_context-policy-effective-resolution-step3.md`](2026-12-04_context-policy-effective-resolution-step3.md) | 上下文管理 Step 3：统一生效策略、模型优先级与交叉字段校验 |
| 12-04 | [`2026-12-04_harness-context-policy-step4.md`](2026-12-04_harness-context-policy-step4.md) | 上下文管理 Step 4：HARNESS 安全策略、默认 Flush 与前端配置收敛 |
| 12-04 | [`2026-12-04_context-telemetry-step5.md`](2026-12-04_context-telemetry-step5.md) | 上下文管理 Step 5：调用链上下文指标、200 轮验收与前端可读展示 |
| 12-04 | [`2026-12-04_context-management-release-step6.md`](2026-12-04_context-management-release-step6.md) | 上下文管理 Step 6：最终配置矩阵、数据库迁移、兼容回滚与上线说明 |

## 2026-12-05 · 上下文管理验收

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 12-05 | [`2026-12-05_context-management-acceptance-cases.md`](2026-12-05_context-management-acceptance-cases.md) | REACT / HARNESS 上下文配置、调用链指标、长会话和页面验收用例 |
| 12-05 | [`2026-12-05_agent-sandbox-java21-sop.md`](2026-12-05_agent-sandbox-java21-sop.md) | Kubernetes agent-sandbox + Java 21 Runtime 标准部署、升级、回滚与清理 SOP |

## 2026-12-06 · HARNESS 默认沙箱

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 12-06 | [`2026-12-06_harness-default-sandbox-persistence.md`](2026-12-06_harness-default-sandbox-persistence.md) | 默认沙箱、TOS 快照、MySQL StateStore 与执行锁 |
| 12-06 | [`2026-12-06_tos-workspace-config-crud.md`](2026-12-06_tos-workspace-config-crud.md) | TOS 工作区配置仓库、页面 CRUD、revision 同步与旧数据迁移 |
| 12-06 | [`../../../.docs/develop/2026-12-06-observability-obs03-06.md`](../../../.docs/develop/2026-12-06-observability-obs03-06.md) | OBS-03～06：队列指标、requestId/MDC、上下文传播与健康分组 |

## 2026-12-07 · Agent 定时任务

| 日期 | 文档 | 主题 |
| --- | --- | --- |
| 12-07 | [`2026-12-07_agent-schedule-runtime.md`](2026-12-07_agent-schedule-runtime.md) | 页面与 Agent 对话共用的 Quartz 定时任务、运行记录和执行链路 |
| 12-07 | [`../../../.docs/develop/2026-12-07-context-observability-acceptance.md`](../../../.docs/develop/2026-12-07-context-observability-acceptance.md) | 上下文管理与可观测联合验收：配置、裁剪、Flush、链路指标与异常定位 |

## 跨阶段资料

- [`../agent-production-readiness.md`](../agent-production-readiness.md)：生产就绪检查清单
- [`../agentscope-service-frontend-anatomy.md`](../agentscope-service-frontend-anatomy.md)：AgentScope Service 架构预研
- [`../gitlab-api-tools.md`](../gitlab-api-tools.md)、[`../gitlab-api-workspace-tools.md`](../gitlab-api-workspace-tools.md)：GitLab 工具 API 化
- [`../analysis/`](../analysis/)：SkyWalking 生产链路分析
- [`../archive/db-migrations/`](../archive/db-migrations/)：历史 SQL 迁移
