# 运行态工作区浏览代码与 Nacos 可见目录

## 背景

Harness 的真实 Git 工作区位于会话沙箱 `/workspace/code/<repo>/<branch>`。此前：

- `snapshot.exclude-paths` 默认排除 `code/`，代码不会进入 TOS 会话快照。
- 工作区页面的“运行态文件”只允许 `MEMORY.md` 和 `memory/**`。

因此 Agent 已成功 clone 的代码只能在运行中的沙箱里看到，页面无法回溯。

## 结果

- TOS 会话快照保留 `code/`，缓存和构建产物继续排除。
- “运行态文件”可按会话只读浏览 TOS 快照中的配置目录。
- `MEMORY.md` 与 `memory/**` 继续从工作区 PVC 读取，因为它们不由沙箱快照持久化。
- 隐藏文件（包括 `.git`、`.env`）不会展示；读取文件内容仍受单次字节数限制。
- 页面可浏览路径由 Nacos 控制，修改后不再需要为增减目录重新发版。

## Nacos YAML

配置：`dataId=md-agent-platform`，`group=DEFAULT_GROUP`。

```yaml
agent-platform:
  runtime:
    workspace:
      runtime-visible-paths:
        - code/
        - memory/
        - MEMORY.md

  sandbox:
    snapshot:
      exclude-paths:
        - node_modules/
        - target/
        - dist/
        - build/
        - .gradle/
        - .cache/
```

约定：

- 目录规则以 `/` 结尾，例如 `code/`、`outputs/reports/`。
- 文件规则不带结尾 `/`，例如 `MEMORY.md`。
- `runtime-visible-paths` 是页面只读浏览白名单；未列出的快照文件不会通过接口返回。
- `snapshot.exclude-paths` 决定是否持久化；若一个目录被这里排除，即使加入页面白名单也不可见。

## 生效范围

这项改动只让以后生成的 TOS 会话快照包含 `code/`。历史 run 在此前上传时已经排除了
`code/`，不能从历史快照中补回；需要重新执行一次会话或让 Agent 重新 clone。
