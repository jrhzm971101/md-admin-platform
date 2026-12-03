# Md-Agent-Platform 业务代码迁移至一体化平台（md-admin-platform）

> 迁移时间：2026-09-23
> 源工程：`D:\jinran\code\Md-Agent-Platform`
> 目标工程：`D:\jinran\code\md-admin-platform\agent-platform`
> 备份：`D:\jinran\code\_migration-backup\agent-platform-20260923`（迁移前目标全量快照，含旧源码与旧资源）

---

## 一、结论摘要

本次是**同源工程的版本追赶式迁移**，不是异构搬迁——目标 `agent-platform` 本身就是本项目的
一份**早期快照**（模块划分、groupId、包名完全一致，`docs` 与三个模块的源码均为源工程的真子集）。
因此迁移策略定为：**以源工程为唯一事实来源，对目标做精确镜像（mirror），保留目标独有的 Maven 骨架**。

| 维度 | 结果 |
| --- | --- |
| 迁移方式 | `robocopy /MIR` 逐模块镜像（保留目标 `agent-platform/pom.xml` 的父 POM 结构） |
| 业务代码 | 3 个模块 373 个文件全部对齐，**哈希零差异** |
| 依赖变更 | 仅 `md-agent-server/pom.xml`：新增 10 项、移除 1 项 |
| 编译 | `mvn -o -DskipTests clean compile` **BUILD SUCCESS** |
| 测试 | `mvn -o test` **365 项全绿**（server 342 + bootstrap 23），0 失败 0 错误 |
| Maven 架构 | 目标根 `md-admin-platform/pom.xml` **未触碰**；目标 `agent-platform/pom.xml` **未改动** |

---

## 二、迁移范围

| # | 内容 | 源 | 目标 | 处理方式 | 数量 |
| --- | --- | --- | --- | --- | --- |
| 1 | `md-agent-model` | `Md-Agent-Platform/md-agent-model` | `agent-platform/md-agent-model` | 整模块镜像 | 15 文件 |
| 2 | `md-agent-server` | `Md-Agent-Platform/md-agent-server` | `agent-platform/md-agent-server` | 整模块镜像 | 314 文件 |
| 3 | `md-agent-bootstrap` | `Md-Agent-Platform/md-agent-bootstrap` | `agent-platform/md-agent-bootstrap` | 整模块镜像（含 `resources/db/*.sql`） | 44 文件 |
| 4 | 设计文档 | `Md-Agent-Platform/docs` | `agent-platform/docs` | 目录镜像 | 26 文件（新增 21） |
| 5 | 运行时资产 | `Md-Agent-Platform/workspace` | `agent-platform/workspace` | 目录复制，**排除 `workspace/code`** | 324 文件 / 18.9 MB |

### 2.1 为什么可以「镜像」而不是「逐个合并」

迁移前做了逐文件哈希比对，结论是目标为**真子集 + 少量过期版本**：

- `md-agent-model`：15 / 15 文件全部相同；
- 三个模块共 144 个同名文件，其中 **121 个字节级相同**，仅 **23 个不同**——
  抽查方向一致：目标的 `AgentController` 还留在 `server/agent/`（源已上移到
  `bootstrap/controller/`）、`AgentPlatformProperties` 只有 41 行（源 127 行，多出
  控制面元数据库 / state 库 / 工作区 KV 库三段配置）、`application.yml` 仍指向
  `ikb_risk_control` 且 398 行（源 411 行，已切到 `md-agent-platform` 库）。
- 目标 `docs` 的 5 个文件全部是源 `docs` 的子集。

也就是说，目标侧不存在需要保留的独有业务实现，镜像不会丢东西。

---

## 三、Maven 架构：遵守「不动目标架构」的约束

| 文件 | 处理 | 说明 |
| --- | --- | --- |
| `md-admin-platform/pom.xml`（一体化平台根 POM） | **未触碰** | 7 模块聚合、`dependencyManagement`（spring/cloud/alibaba BOM、nacos-client、md-common-core、md-security-starter）、`pluginManagement`（含 `<parameters>true</parameters>`）全部保持原样 |
| `agent-platform/pom.xml`（agent 平台聚合 POM） | **未改动** | 保持 `parent = com.md.admin:md-admin-platform`、自有 properties 与 swagger/okio 的 `dependencyManagement`、spring-boot-maven-plugin `skip=true` |
| `md-agent-model/pom.xml` | 未变化（本就相同） | — |
| `md-agent-bootstrap/pom.xml` | 未变化（本就相同） | 保留 `repackage` 执行绑定 |
| `md-agent-server/pom.xml` | **更新** | 补齐源工程的依赖集合（见下节） |

### 3.1 `md-agent-server/pom.xml` 依赖变更清单

**新增（10 项）**

| # | 坐标 | 用途 |
| --- | --- | --- |
| 1 | `org.springframework.boot:spring-boot-starter-webflux` | 替换 `starter-web`：SSE 直接返回 `Flux<ServerSentEvent>`，与官方 agentscope-service 技术栈一致 |
| 2 | `com.baomidou:mybatis-plus-spring-boot3-starter` | 控制面元数据 / 工作流运行记录的 ORM（Boot 3 / jakarta 版本） |
| 3 | `io.agentscope:agentscope-extensions-jdbc` | 官方 JDBC 分布式存储扩展 |
| 4 | `io.agentscope:agentscope-extensions-skill-mysql-repository` | Skill 走 MySQL 仓库（不造轮子） |
| 5 | `io.agentscope:agentscope-extensions-channel-wecom` | 企微 channel |
| 6 | `io.agentscope:agentscope-extensions-channel-feishu` | 飞书 channel |
| 7 | `io.agentscope:agentscope-extensions-channel-dingtalk` | 钉钉 channel |
| 8 | `io.agentscope:agentscope-extensions-channel-gitlab` | GitLab channel |
| 9 | `org.eclipse.jgit:org.eclipse.jgit`（`dependencyManagement`） | 锁 7.7.1，覆盖 BOM 的 6.10.1（打不开 git worktree） |
| 10 | `org.eclipse.jgit:org.eclipse.jgit.ssh.apache`（`dependencyManagement`） | 同上，与 `ssh.apache.agent` 版本对齐 |

**移除（1 项）**

| 坐标 | 原因 |
| --- | --- |
| `org.springframework.boot:spring-boot-starter-web` | 已被 `webflux` 取代；两者共存会同时启用 MVC 与 WebFlux 两套自动配置 |

> 版本来源全部落在已存在的属性上，无需新增属性：
> `${jgit.version}` / `${agentscope-version}` / `${okhttp.version}` 等由 `agent-platform/pom.xml` 提供，
> `${mybatis-plus.version}`(3.5.14) / `${nacos-client.version}`(3.2.4) 由**根 POM** 提供。

---

## 四、随迁移删除的目标侧遗留文件（3 个）

| 文件 | 删除理由 |
| --- | --- |
| `md-agent-server/.../server/agent/AgentController.java` | 控制器已统一收敛到 bootstrap 模块（`com.md.agentplatform.controller.*`），server 模块不应再出现 Web 注解 |
| `md-agent-server/.../server/messaging/config/MessagingProperties.java` | 已被 `channel` 落库 + 每 Bot 凭据模型（`WeComBotCredentials`）取代，全仓无引用 |
| `md-agent-bootstrap/.../controller/TestController.java` | 旧位置的临时文件；源工程已迁移到 `controller/test/TestController.java` |

---

## 五、未迁移内容及理由

| 内容 | 处理 | 理由 |
| --- | --- | --- |
| `workspace/code/`（20.4 MB / 6081 文件） | **不迁移** | agent 运行时克隆的业务仓库（lms / mindigital-risk / mintech-digiops），属于运行产物而非平台资产，由 agent 按需重新 clone |
| `Md-Agent-Platform/logs/` | 不迁移 | 运行日志 |
| `Md-Agent-Platform/.idea/` | 不迁移 | 本机 IDE 配置 |
| `Md-Agent-Platform/.claude/settings.local.json` | 不迁移 | 保留目标侧同名文件（本机偏好，不应被覆盖） |
| 目标 `.workspace/`（agentspec / prompt / skills） | **保留不删** | 目标侧历史数据。迁移后配置为 `workspace-root: workspace`，该目录已不再被引用，确认无价值后可手工删除 |

---

## 六、配置继承关系（迁移后 agent-platform 的运行时配置来源）

```
md-agent-bootstrap/src/main/resources/
├── bootstrap.yml   # 端口 + Nacos 坐标 + 环境选择（2026-09-24 起端口为 9091，
│                   #   连不连 Nacos 由 SPRING_PROFILES_ACTIVE 决定：不设=local 全本地，prod 才连）
├── application.yml # 数据源 / Redis / ES / 模型 / 控制面库名 / workspace-root / channel
├── db/*.sql        # 控制面、trace、channel、env、model、workflow、workspace-kv 建表脚本（11 份）
├── certs/          # ES 自签证书
├── es/Mapping.json
├── k8s/            # 部署模板
└── xxljob/
```

`workspace-root` 由 `.workspace` 改回 `workspace`（源工程语义），因此镜像后的 `workspace/`
即为运行时工作根：`harness/`（harness agent 工作区）、`agents/`（MD 兜底定义）、
`datasource/mysql/ddl`（SQL 工具元数据）、`single/`（早期单机模式的 skill/state，已由 MySQL 取代）。

> 注意：`single/statestore` 与 `single/skills` 是**文件态历史的遗留**——当前 state 落
> `md_agent_state` 库、Skill 落 MySQL 仓库，这两处已不参与运行，保留仅为追溯。

---

## 七、验证记录

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| 模块一致性 | 逐文件 SHA-256 比对（3 模块） | `mismatch=0` |
| 编译 | `mvn -o -DskipTests clean compile` | **BUILD SUCCESS**（model 22 class / server 374 class / bootstrap 46 class + 19 资源） |
| 单元测试 | `mvn -o test` | **Tests run: 365, Failures: 0, Errors: 0, Skipped: 0** |
| 编译参数保留 | `javap -v` 检查 `MethodParameters` | 参数名（`agent` / `path` 等）保留 → 父 POM 的 `<parameters>true</parameters>` 已生效，不会出现 `Name for argument of type [java.lang.String] not specified` |
| 产物核对 | `target/classes` 资源清单 | 11 份 DDL + yml + 证书 + k8s 模板齐全 |

使用的 Maven：`D:\jinran\maven\apache-maven-3.9.10-bin\apache-maven-3.9.10`，JDK 21.0.11，离线模式 `-o`。

---

## 八、遗留事项与后续建议

| # | 事项 | 建议 |
| --- | --- | --- |
| 1 | 数据库脚本 | 目标环境库（`md-agent-platform`）需执行 `resources/db/` 下 DDL：`control-plane-schema.sql`、`trace-schema.sql`、`channel-schema.sql`、`env-schema.sql`、`model-schema-upgrade-*`、`workflow-schema*.sql`、`workspace-kv-schema-upgrade-*`；另需 `md_agent_state`、`md_agent_workspace` 两个独立库（框架自动建表） |
| 2 | 端口冲突 | **已解决（2026-09-24）**：端口统一为 网关 8080 / iam 9090 / agent **9091** / data 9092，冲突消失。9090 现在归 md-iam |
| 3 | 网关/安全接入 | 目标根 POM 已管理 `md-common-core` 与 `md-security-spring-boot-starter`，但本次**未**给 agent-platform 加上这两个依赖（保持目标原有依赖集合不变）。若要让 agent 平台接入统一鉴权，需另行设计 |
| 4 | `.workspace` 清理 | 确认无用后可删除目标遗留的 `.workspace/`，避免与新的 `workspace/` 混淆 |
| 5 | 前端 | 控制平面前端在 `D:\jinran\code\agent-contro-plane`，**不在本次迁移范围**；如一体化平台需要自带前端，需另外规划 |
| 6 | 配置外置 | `application.yml` 内含真实凭据（企微/飞书/模型 Key 等），一体化平台若走 Nacos 配置中心，建议改为从配置中心加载 |

---

## 九、一句话总结

目标 `agent-platform` 原本就是本项目的旧快照，本次以**源工程为唯一事实来源做精确镜像**：
业务代码 373 文件哈希零差异、依赖仅动 `md-agent-server`（+10 / -1）、
`md-agent-bootstrap` 的 11 份 DDL 与 `workspace/` 运行时资产一并落位，
编译通过、365 项测试全绿，且**目标一体化平台的 Maven 架构未被触碰**。
