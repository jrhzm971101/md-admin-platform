# 环境多实例选择与对话默认落点

> 日期：2026-12-25
> 范围：Agent Platform 后端、Agent 控制台前端

## 背景

环境目录已经支持「环境 → 分组 → 实例」三级结构，但多数环境工具此前只接收
`environment`。当一个环境的分组绑定了多个实例、又没有 `default` 时，Agent 没有
稳定办法知道有哪些实例，只能猜测或误选；MySQL、NineData 还各自维护了一套旧实例参数。

本次把实例选择收口为统一协议：环境工具都使用可选参数 `instance`，Agent 先读取环境
实际绑定的实例清单，再按用户语义选择。多实例且无默认实例时坚持显式选择，不自动取第一个。

## 1. 实例发现接口

新增只读 HTTP 接口：

```http
GET /api/environment-instances?environment=ghana-test&group=nacos
```

- `environment`、`group` 均可选；不传时返回全部环境绑定。
- 返回环境、分组、实例的 code 与展示名，以及 `defaultInstance` 信息。
- 不返回 URL、用户名、密码、Token 等任何连接配置或凭据。

Agent 侧新增同名只读工具 `list-environment-instances`。它不依赖工具组激活，装配
Toolkit 时自动注册；已有同名工具则不会覆盖。

返回结构示例：

```json
{
  "success": true,
  "environments": [
    {
      "environment": "ghana-test",
      "displayName": "加纳测试",
      "groups": [
        {
          "group": "nacos",
          "groupDisplayName": "Nacos",
          "instanceSelectionRequired": true,
          "instances": [
            {
              "instance": "ghana-test",
              "instanceDisplayName": "加纳测试环境Nacos",
              "defaultInstance": false
            },
            {
              "instance": "ghana-test-offline",
              "instanceDisplayName": "加纳跑批离线Nacos",
              "defaultInstance": false
            }
          ]
        }
      ]
    }
  ]
}
```

## 2. 工具调用规则

所有带 `environment` 参数的环境工具统一新增可选 `instance`：

- 分组只有一个绑定实例：可省略，自动使用唯一实例。
- 分组绑定了 `default`：可省略，使用 `default`。
- 多实例且无 `default`：必须显式传 `instance=<实例编码>`。
- 实例编码不属于当前环境分组时，工具直接返回可用实例清单并失败，不静默回退。
- Agent 依据展示名向用户确认实例含义，但调用工具时传实例编码，不传展示名。

模型可见参数只保留新参数 `instance`；MySQL 的 `mysqlInstance`、NineData 的
`ninedataInstance` 已删除，不保留旧模型参数兼容层。底层 Java 辅助重载仅用于已有代码
与测试调用，不进入工具 schema。

## 3. 运行时注入

各工具方法都声明 `instance`，但不重复编写实例路由代码：

1. `EnvironmentInstanceToolInterceptor` 在工具执行前读取调用参数中的 `instance`。
2. `EnvironmentInstanceContext` 把实例编码绑定到当前工具执行线程。
3. `EnvironmentRegistry` 的单参数访问器（`nacos(env)`、`k8s(env)`、`gitlab(env)` 等）
   读取当前上下文，转交 `EnvironmentCatalog.project(env, group, instance, type)`。
4. 工具结束后在 `doFinally` 中恢复 ThreadLocal，避免并行工具调用串实例。

MySQL、NineData 仍可直接按显式参数解析；无论走哪条路径，最终都落到同一个实例目录。

## 4. 前端对话默认落点

- 点击「对话」进入裸 `/chat`：先读取最近一条执行，默认选择该执行所属的 Agent；
  没有执行历史或该 Agent 不可见时才回落到第一个 Agent。
- 进入 `/chat/:agentId` 且 URL 未指定会话：默认打开该 Agent 最近一次有快照的会话。
- 若浏览器里仍有该 Agent 未收口 run，优先由后台 run 恢复逻辑接管，不被最近会话覆盖。
- 点击「新对话」后不再自动拉回历史会话。

## 5. 验证

自动化覆盖：

- `EnvironmentInstanceFeatureTest`：拦截器清理、真实 Toolkit 调用透传、注册中心路由、
  安全元数据、工具 schema 的可选 `instance`。
- `EnvironmentCatalogInstanceTest`：默认/唯一/多实例规则、显式未知实例失败、
  环境绑定视图只输出安全字段。
- 前端路由冒烟：`/chat` 按最近执行选择 Agent、`/chat/:agentId` 自动打开最近会话、
  历史会话交互与运行态恢复不回退。

本次只提交代码与测试，不在线上部署或重载 Agent；部署后新接口与工具 schema 才会生效。
