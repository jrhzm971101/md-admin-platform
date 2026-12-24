# Harness 对话进度降噪与轨迹折叠

## 背景

Harness 长任务中，每个工具调用的开始 / 结束都会生成聊天 `tool` 帧，并在
`md_agent_run_event` 中写入 STARTED / COMPLETED 两行。一次包含 570 次工具调用的 run
产生了 1,878 条轨迹事件，对话框也会随命令数量线性增长。

## 对话页：关键进展模式

- Harness 对话不再把原始工具 `start/end` 逐条发送给页面；React 对话保持原有逐工具进度。
- 新增统一的 `AgentToolProgressPolicy`：
  - 折叠：`read_file`、`list_files`、`glob_files`、`grep_files`、`memory_search`、
    `task_list`、`wait_async_results`、`web_search`、`web_fetch` 等高频只读/轮询工具；
  - 保留：子 Agent 派发与结果、文件写入/修改、产物导出、Git 提交推送、构建/测试/部署命令、
    其他可能产生业务副作用的工具；
  - 工具失败始终单独反馈。
- `tool_action` 现在携带 `phase`、`state`、`kind`，关键动作按开始/结束生命周期更新同一步骤。
- 前端只在出现新的模型决策文字时创建新步骤；同一阶段内的多次工具调用复用一个步骤，
  详情默认折叠，最多保留 12 条近期关键详情，所有失败项保留。
- 子 Agent 进度合并到一个“执行子 Agent 任务”步骤，不再因为单个子步骤报错而不断创建新步骤。

## 轨迹存储：SUMMARY / FULL

新增配置：

```yaml
agent-platform:
  runtime:
    trace:
      tool-detail-mode: SUMMARY   # SUMMARY | FULL
```

也可用环境变量 `TRACE_TOOL_DETAIL_MODE=FULL` 临时切回全量逐工具轨迹。

- `SUMMARY`：关键工具和所有失败工具仍按 STARTED / COMPLETED 一对事件落库；普通成功工具
  不再逐个建 stage，run 收口时写入一条“常规工具调用汇总 · N 项”节点，保留按 Agent/工具的计数。
- `FULL`：保持旧行为，每个工具调用都单独落一对事件。
- 代码默认值为 `SUMMARY`，即使部署配置省略该项也会启用折叠；排障时可显式覆盖为 `FULL`。
- 折叠节点时间取最后一个普通工具完成时刻、耗时为 0，避免在调用树中错误包住其他阶段。
- 运营分析事实表（模型 / 工具调用事实）不受影响。

## 验证

- 后端定向测试覆盖工具分类、SUMMARY 折叠、失败工具保留、Harness SSE 屏蔽原始工具帧；
- 前端覆盖关键 `tool_action` 建步骤、同阶段合并、详情上限和子 Agent 单步骤复用；
- 后端编译通过，前端 `vue-tsc` 与对话测试通过。
