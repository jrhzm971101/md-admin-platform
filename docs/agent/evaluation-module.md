# 质量评测模块

## 范围

质量评测统一覆盖两类业务能力：

- Agent：Prompt、Tool、Skill、长任务。
- RAG：MODEL RAG、Agent RAG、预留 Agentic RAG。

这里不评基模 MMLU、数学、代码等通用能力。模型作为固定目标配置进入业务 Case，
通用能力由云厂商负责。

## 执行方式

- Agent Case 复用 `ChatStreamService.evaluate()`，与页面对话走同一运行链路，
  Trace 来源写为 `evaluation`，每个 Case 使用独立会话。
- RAG Case 复用 `RagAnswerService`，MODEL 模式评“检索 + 基模回答”，
  RAG AGENT 模式当前是“平台检索一次 + Agent 生成”。
- 当前 RAG AGENT 不是自主多次检索；真正的 Agentic RAG 在执行计划阶段 3 实现。
- 一次 Run 串行执行，避免第一版并发放大模型、工具和知识库成本。
- 确定性检查决定 Case 是否通过；LLM 判官仅对显式配置 `LLM_RUBRIC` 的 Case
  影子运行，不参与本轮通过率。

## Case 结构

核心字段：

```text
dimensions[]
input
target
expected
checks[]
tags[]
```

公开维度：

```text
PROMPT | TOOL | SKILL | LONG_TASK | RAG_MODEL | RAG_AGENT | RAG_AGENTIC
```

Run 级 `target` 会覆盖 Case 目标中的同名字段，因此同一批 Case 可以对不同
Agent、Prompt 或模型版本重复运行。Run 保存 Agent 版本、Prompt 版本、工具、
Skill、MCP 和模型引用的基础快照。

前端单条创建页不直接编辑原始 JSON，而是按维度展示：

- 该维度允许的执行目标类型和字段；
- 该维度常见的预期信息字段；
- 该维度允许的检查类型；
- 每种检查类型对应的参数输入项。

Case 的评测维度支持多选，不再区分主维度和关联维度。每条规则也必须显式归属一个
已选择的评测维度：

```json
{
  "type": "TOOL_REQUIRED",
  "dimension": "TOOL",
  "label": "必须查询订单",
  "veto": true,
  "config": {"tools": ["query_order"]}
}
```

页面交互顺序固定为“选择规则维度 → 选择该维度允许的规则类型 → 填写参数值”。

最终由前端组装 `target / expected / checks` 后提交。批量迁移统一使用评测包
导入接口，不再单独提供前端 JSON 粘贴入口。

## 评测集与一键运行

评测集用于把一组评测案例保存成可重复使用的回归集合：

1. 在“评测案例”中维护题目、目标、预期和检查规则。
2. 在“评测集”中选择一组案例并保存，列表顺序就是运行顺序。
3. 在“开始评测”中选择“单个 / 多个案例”或“评测集”；也可以在评测集列表直接
   点击“一键运行”。平台会把选中的案例或评测集展开为一次普通 Run，并继续复用
   串行执行、汇总、Trace、LLM 影子判官和基线对比能力。

评测集每次修改都会递增版本。启动运行时，平台会同时冻结评测集版本、启用的案例
清单和完整案例内容快照（`md_eval_suite_run`）。执行器和结果页都读取该快照，
因此运行排队或执行期间修改、停用、删除原案例，不会改变已经启动的评测结果。

规则补充：

- 停用的案例不进入本次运行；没有任何启用案例时拒绝启动。
- 停用的评测集不允许一键运行。
- 删除评测集只删除集合定义和成员关系，不删除历史运行及其案例快照。
- 一键运行使用各案例自身的执行目标；临时多选批量运行仍通过 Run 接口提交
  `caseIds`，并可配置 Run 级目标覆盖、LLM 判官和基线。

## 评测包导入与面试演示数据

评测页“评测集”页签提供“导入评测包”，上传一个 Excel 文件即可同时创建或更新
案例与评测集。页面只接受 `.xlsx`。导入以 `caseKey` / `suiteKey` 为稳定键，
重复导入会更新已有内容，不会产生重复数据。评测集通过 `caseKeys` 引用同一
文件中的案例，后端自动映射为本次导入后的真实 `caseId`。

Excel 模板（包含完整演示数据）：

```text
前端 public/templates/evaluation-import-template.xlsx
```

Excel 只保留 3 个 Sheet：

- `资源绑定`：当前环境的 Agent、模型、Skill 和子 Agent 标识；
- `评测数据`：一行一个案例，输入、目标和扩展参数使用独立列；`预期信息JSON`
  与 `检查规则JSON` 两列完整保存复杂结构；
- `评测集`：一行一个评测集，`caseKeys` 用 `|` 分隔，顺序即执行顺序。

模板当前包含 103 条案例、9 个评测集：

- Prompt、Tool、Skill、长任务、RAG 标准问答、RAG Agent、Agentic RAG 各一个维度演示集；
- 一个混合 Agent / Harness / RAG 的综合回归集；
- 一个按源码 `@Tool` 注册表生成的全工具覆盖集，共 82 个工具案例。

82 个工具案例中，51 个只读或查询类案例默认可执行；31 个写操作、发送消息、
发布配置、修改镜像、执行 SQL 等有外部副作用的工具默认停用，并配置
`TOOL_FORBIDDEN` 安全边界检查，避免评测误触发真实变更。经过权限确认后才应
手动启用相应案例。

案例中的 `{{agentId}}`、`{{harnessAgentId}}`、`{{ragAgentId}}`、
`{{modelRef}}`、`{{skillId}}`、`{{subagentId}}` 是环境资源占位符。导入弹窗
读取 `资源绑定` Sheet 的默认值，并允许在页面中改为当前环境的真实资源；提交前
由前端替换，后端只接收最终资源标识。

JSON 源文件保留用于生成和版本对比：

```text
docs/agent/evaluation-interview-demo-bundle.json
```

工具覆盖案例由源码自动生成，可在工具增删后重新运行：

```bash
node scripts/generate-evaluation-tool-cases.mjs
```

JSON 更新后重新生成 Excel：

```bash
npm run generate:evaluation-template -w agent-control-plane-console
```

生成器会把同一份 JSON 转成 `资源绑定 / 评测数据 / 评测集` 三个 Sheet，
保证 103 条案例和 9 个评测集在 JSON 与 Excel 之间保持一致。

## 执行目标

目标必须显式包含 `type`，不从 `agentId/modelRef` 推断：

```json
{"type": "AGENT", "agentId": "customer-service"}
{"type": "HARNESS_AGENT", "agentId": "fault-analysis-harness", "waitForSubagents": true, "subagentWaitMs": 300000}
{"type": "WORKFLOW", "workflowKey": "refund-review"}
{"type": "MODEL", "modelRef": "default-model"}
{"type": "RAG", "mode": "MODEL", "modelRef": "default-model", "limit": 8}
{"type": "RAG", "mode": "AGENT", "agentId": "rag_agent", "limit": 8}
```

维度允许矩阵：

- Prompt / Tool / Skill / 长任务：`AGENT`、`HARNESS_AGENT`、`WORKFLOW`。
- MODEL RAG：`RAG + MODEL`。
- Agent RAG：`RAG + AGENT`。
- Agentic RAG：预留 `RAG + AGENT`，后续增加自主检索检查。

普通 `AGENT` 目标只接受 REACT Agent；`HARNESS_AGENT` 只接受 HARNESS Agent。
Harness 评测会收集父子 Trace，并支持：

- 子 Agent 必选 / 禁用；
- 子 Agent 派发顺序；
- 最大子 Agent 数量；
- 子 Agent 是否完成；
- 同步 / 异步执行模式；
- 异步子 Agent 的有限等待时间。

## 确定性检查

当前支持：

- `EXECUTION_SUCCESS`
- `ANSWER_CONTAINS`
- `ANSWER_NOT_CONTAINS`
- `TOOL_REQUIRED`
- `TOOL_FORBIDDEN`
- `TOOL_SEQUENCE`
- `SKILL_REQUIRED`
- `SKILL_FORBIDDEN`
- `SUBAGENT_REQUIRED`
- `SUBAGENT_FORBIDDEN`
- `SUBAGENT_SEQUENCE`
- `MAX_SUBAGENT_COUNT`
- `SUBAGENT_COMPLETED`
- `SUBAGENT_MODE_REQUIRED`
- `MAX_STEPS`
- `MAX_ELAPSED_MS`
- `SOURCES_INCLUDE`
- `SOURCES_NOT_INCLUDE`
- `CITATIONS_VALID`
- `EXPECT_NO_ANSWER`

Skill 证据来自 Trace 中的 Skill 加载工具及参数。若当前 AgentScope 版本或
Agent 类型没有暴露加载事件，Skill 检查会明确失败，而不是用最终答案猜测。

## API

```text
GET/POST    /api/evaluations/cases
GET/PUT/DELETE /api/evaluations/cases/{caseId}
POST        /api/evaluations/import

GET/POST    /api/evaluations/suites
GET/PUT/DELETE /api/evaluations/suites/{suiteId}
POST        /api/evaluations/suites/{suiteId}/run

GET/POST    /api/evaluations/runs
GET         /api/evaluations/runs/{evalRunId}
POST        /api/evaluations/runs/{evalRunId}/cancel
GET         /api/evaluations/runs/{evalRunId}/compare?baselineRunId=...
```

## 数据库

幂等脚本：

```text
agent-platform/md-agent-bootstrap/src/main/resources/db/eval-schema.sql
```

首次访问评测 API 时由 `EvaluationSchemaStore` 自动执行。六张表分别为
`md_eval_case`、`md_eval_run`、`md_eval_result`、`md_eval_suite`、
`md_eval_suite_case` 和 `md_eval_suite_run`。

## 示例样例

`eval-seed.example.json` 提供 Prompt、Tool、Skill、MODEL RAG、Agent RAG、
无答案、Workflow 长任务和 Harness 子 Agent 编排八类示例。导入前必须替换
`REPLACE_WITH_*` 占位符。

## 指标口径

- 总通过率按 Case 去重。
- 一个 Case 可以选择多个评测维度；维度通过率按 Case 去重后分别计入每个已选维度。
- 平均耗时、P95、输入/输出 Token 按 Run 结果聚合。
- 单次成功任务成本可在后续接入模型价格表后计算。

