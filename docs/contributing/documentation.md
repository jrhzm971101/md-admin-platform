# 文档管理规范

## 1. 唯一入口

[文档中心](../README.md)是项目文档的唯一总入口。新增、移动或废弃文档时，必须在同一个提交中更新入口索引。

## 2. 分类

| 类型 | 推荐位置 |
| --- | --- |
| 总体架构、跨平台治理 | `docs/architecture/`、`docs/security/` |
| Agent 领域实现与开发记录 | `docs/agent/` |
| Data 领域契约与字典 | `docs/data/` |
| 部署与运维 | `docs/deployment/`、`docs/operations/` |
| 开发记录、验收和测试场景 | `docs/changelog/agent/`、`docs/changelog/platform/` |
| 数据库变更与迁移说明 | `docs/database/` |
| 历史材料 | `docs/agent/archive/`、`docs/deployment/legacy-k8s/` |
| 模块启动与配置 | 模块 `README.md` |

## 3. 命名

- 开发记录：`YYYY-MM-DD_主题.md` 或 `YYYY-MM-DD-主题.md`
- SOP：`日期_系统或流程_SOP.md`
- 验收：`日期_功能_acceptance*.md`
- 阶段文档保留 Step 编号，便于看出依赖顺序

## 4. 状态与边界

设计或开发文档开头应写明日期、前置能力、适用范围、当前边界和关联路线图。过时但有历史价值的文档标记为历史快照并移到归档索引，不直接删除。

## 5. 链接

- 优先使用相对路径。
- 移动前搜索全仓引用。
- 不在多个索引复制完整正文。
- 不依赖本地绝对路径。
- 提交前执行 `pwsh scripts/check-docs.ps1`，检查旧目录回流和 Markdown 断链。

## 6. 内容安全

禁止提交密码、AccessKey、SecretKey、JWT、数据库密码和未脱敏个人信息。示例统一使用 `REPLACE_ME`、`<token>` 等占位符。

## 7. Definition of Done

实现类文档至少包含：问题与目标、方案取舍、数据/接口/配置变化、兼容与回滚、验证方式、当前边界，以及总入口索引更新。

