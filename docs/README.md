# md-admin-platform 文档中心

> 本文件是项目文档的唯一总入口。现有文档保留原路径兼容历史链接，查找和新增规则统一从这里开始。

## 1. 快速入口

| 场景 | 入口 |
| --- | --- |
| 新成员了解系统 | [总体架构](../.docs/ARCHITECTURE.md) |
| Agent 平台开发 | [Agent 平台文档导航](agent-platform.md) |
| 上下文管理机制 | [机制与原理](context-management.md) |
| 部署与可观测 | [部署与可观测](operations.md) |
| 页面验收 | [验收与测试](acceptance.md) |
| 数据库脚本 | [数据库说明](../agent-platform/md-agent-bootstrap/src/main/resources/db/README.md) |
| 历史迁移 | [迁移归档](../agent-platform/docs/archive/db-migrations/README.md) |
| 文档规范 | [文档管理规范](DOCUMENTATION.md) |

## 2. 架构与路线

| 文档 | 内容 |
| --- | --- |
| [ARCHITECTURE.md](../.docs/ARCHITECTURE.md) | 多平台总体架构、服务边界与部署约定 |
| [RBAC.md](../.docs/RBAC.md) | 用户、角色、平台成员和资源授权模型 |
| [平台成熟度路线图](../agent-platform/docs/develop/2026-11-17_platform-maturity-roadmap.md) | 能力组合、阶段目标、指标与优先级 |
| [生产就绪检查](../agent-platform/docs/agent-production-readiness.md) | Agent 上线前检查项与已知风险 |

## 3. 平台专题

| 平台 | 文档 |
| --- | --- |
| Agent | [Agent 平台 README](../agent-platform/README.md)、[文档导航](agent-platform.md) |
| Data | [Data 平台 README](../data-platform/README.md) |
| Personnel | [Personnel 平台 README](../personnel-platform/README.md) |
| IAM / Gateway | [ARCHITECTURE.md](../.docs/ARCHITECTURE.md)、[RBAC.md](../.docs/RBAC.md) |

## 4. 部署与可观测

完整索引见 [部署与可观测](operations.md)。

- [K3s 部署说明](../deploy/demo/k8s/README.md)
- [可观测与运营优化速记](observability-operations-summary.md)
- [可观测 OBS-03～06](../.docs/develop/2026-12-06-observability-obs03-06.md)
- [Agent Sandbox Java 21 SOP](../agent-platform/docs/develop/2026-12-05_agent-sandbox-java21-sop.md)
- [Harness 默认沙箱与持久化](../agent-platform/docs/develop/2026-12-06_harness-default-sandbox-persistence.md)
- [TOS 工作区配置 CRUD](../agent-platform/docs/develop/2026-12-06_tos-workspace-config-crud.md)

## 5. 验收与测试

完整索引见 [验收与测试](acceptance.md)。

- [上下文管理页面验收](../agent-platform/docs/develop/2026-12-05_context-management-acceptance-cases.md)
- [上下文管理与可观测联合验收](../.docs/develop/2026-12-07-context-observability-acceptance.md)
- [权限页面验收](../.docs/develop/2026-12-05-permission-ui-acceptance-test.md)

## 6. Agent 运行时

- [运行链路观测](../agent-platform/docs/develop/2026-09-20_runtime-trace-observability.md)
- [同会话执行协调](../agent-platform/docs/develop/2026-12-04_runtime-run-coordination-step2.md)
- [持久化取消](../agent-platform/docs/develop/2026-12-04_runtime-cancellation-step3.md)
- [待审批调用持久化](../agent-platform/docs/develop/2026-12-04_pending-confirmation-persistence-step4.md)
- [Agent 定时任务](../agent-platform/docs/develop/2026-12-07_agent-schedule-runtime.md)

## 7. 上下文管理

- [机制与原理](context-management.md)
- [可观测与运营优化速记](observability-operations-summary.md)
- [REACT 上下文守卫](../agent-platform/docs/develop/2026-12-04_react-context-guard-middleware.md)
- [配置模型](../agent-platform/docs/develop/2026-12-04_context-policy-config-step2.md)
- [统一策略解析](../agent-platform/docs/develop/2026-12-04_context-policy-effective-resolution-step3.md)
- [HARNESS 安全策略](../agent-platform/docs/develop/2026-12-04_harness-context-policy-step4.md)
- [上下文观测](../agent-platform/docs/develop/2026-12-04_context-telemetry-step5.md)
- [发布与迁移](../agent-platform/docs/develop/2026-12-04_context-management-release-step6.md)

## 8. 权限与治理

- [Agent 平台管理](../.docs/develop/2026-12-03-agent-platform-management.md)
- [数据角色与 API 授权](../.docs/develop/2026-12-03-agent-data-role-and-api-authorization.md)
- [工具权限开发日志](../agent-platform/docs/develop/2026-12-03_agent-tool-permission-code-change-log.md)

## 9. 文档目录职责

| 目录 | 职责 |
| --- | --- |
| `docs/` | 根级总入口、跨域导航和统一规范 |
| `.docs/` | 跨平台架构、RBAC、部署、可观测和跨域开发记录 |
| `agent-platform/docs/` | Agent 领域设计、开发记录、SOP 和归档 |
| `data-platform/docs/` | Data 平台契约、字典和 ES 文档 |
| 各模块 `README.md` | 模块启动、配置和边界 |
| `deploy/demo/` | 可执行部署清单和运维说明 |

不为了目录整齐批量移动历史文档，避免破坏既有链接和提交历史。新增长期文档应优先放入根级 `docs/` 的对应分类，并在本入口登记。

