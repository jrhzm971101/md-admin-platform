# k8s 部署清单

服务端一共四个服务，约定是：**只有 md-gateway 有一个 NodePort，其余全部 ClusterIP。**
唯一的入口地址是 `<节点IP>:30909`，入口 nginx 把它当成后端的唯一出口。

## 端口与服务名（与各服务 bootstrap.yml 里的默认值一致）

| 服务 | Service / spring.application.name | 端口 | context-path |
|---|---|---|---|
| md-gateway | `md-gateway` | 8080 | 无 |
| md-iam | `md-iam` | 9090 | 无 |
| agent-platform | `md-agent-platform` | 9091 | 无 |
| data-platform | `data-platform` | 9092 | `/data-platform` |

端口写在 `bootstrap.yml` 的 `${SERVER_PORT:默认值}`，清单里靠同名环境变量覆盖。
**Service 的 `name:port` 就是网关路由 uri 的 host:port**，三处（Service、路由 uri、issuer）
不一致时的表现是 503 或全站 401，所以改端口要一起改。

## 文件与应用顺序

| 顺序 | 文件 | 作用 |
|---|---|---|
| 1 | `00-md-platform-secret.example.yaml` | 密钥模板；复制为 `00-md-platform-secret.yaml` 并替换占位值 |
| 2 | `10-md-iam.yaml` | md-iam：账号、成员、JWT 签发 |
| 3 | `20-md-gateway.yaml` | md-gateway：唯一对外入口，占 NodePort 30909 |
| 4 | `30-data-platform.yaml` | data-platform：指标字典库 |
| 5 | `40-md-agent-platform.yaml` | agent-platform：Service 从 NodePort 改成 ClusterIP，端口 9090 -> 9091，加 prod/环境变量 |

```
cp 00-md-platform-secret.example.yaml 00-md-platform-secret.yaml
# Edit 00-md-platform-secret.yaml before applying it.
kubectl apply -f 00-md-platform-secret.yaml
kubectl apply -f 10-md-iam.yaml
kubectl apply -f 20-md-gateway.yaml
kubectl apply -f 30-data-platform.yaml
kubectl apply -f 40-md-agent-platform.yaml
```

**第 5 步必须在第 3 步之前完成**（或者先 `kubectl delete svc md-agent-platform`）：
30909 原来是 agent-platform 在用，它没让出来之前，gateway 的 Service 会建不出来。

⚠️ **agent-platform 换镜像时要连着改端口**：新镜像默认监听 9091（bootstrap.yml 的
`${SERVER_PORT:9091}`），而线上那份旧 Deployment 的 `containerPort` 还是 9090。
只换镜像不改清单 = Service 把 9091 转到 Pod 的 9090，所有请求 connection refused。
不想动清单也行：给 Deployment 加 `SERVER_PORT=9090`，把应用拉回旧端口。

网关不依赖 iam 先启动：JWKS 是第一次验票时才去拉的，iam 没就绪只会让那几秒的请求 401，
不会把网关拖成 CrashLoop。

## 接口与页面的路径分工

| 路径 | 去哪 | 说明 |
|---|---|---|
| `/` | 入口 nginx 的静态资源 | 门户首页 |
| `/data/` | 入口 nginx 的静态资源 | data-platform 前端（md-data-hub） |
| `/agent/` | 入口 nginx 的静态资源 | Agent 前端（agent-contro-plane） |
| `/personnel/` | 入口 nginx 的静态资源 | Personnel 用户、角色与权限前端 |
| `/api/auth/**`、`/auth/**`、`/user/**`、`/iam/**` | 网关 -> md-iam | 登录 / 刷新 / 登出 / 用户与成员 |
| `/data-platform/**` | 网关 -> data-platform | **接口**前缀（与页面 `/data/` 是两回事） |
| `/agent-platform/**` | 网关 -> md-agent-platform | 同上 |
| `/personnel-platform/**` | 网关 -> personnel-platform | 还没部署，现在返回 503 |

## 集群内地址一律写 Service 名

清单里的地址全是 k8s Service 名，不走 NodePort —— 走 NodePort 等于出集群再绕回来，
多一跳、还依赖节点 IP 不变。

| 依赖 | 集群内地址 | 对应 Service |
|---|---|---|
| MySQL | `mysql:3306` | `mysql`（NodePort 30306 转发到的是同一个） |
| Nacos | `nacos:8848` | `nacos`（8848/TCP、9848/TCP） |
| 各后端服务之间 | 服务名:端口 | 见下 |

**前提是同一个 namespace。** 跨 namespace 要写全名：
`nacos.<namespace>.svc.cluster.local:8848`、`mysql.<namespace>.svc.cluster.local:3306`。

## 环境选择：一个变量决定连不连 Nacos

四个服务的清单里都只有这一行开关：

```
- name: SPRING_PROFILES_ACTIVE
  value: prod
```

它的作用点在每个服务的 `src/main/resources/bootstrap.yml`。每个服务只有**这一个** bootstrap 文件，
里面用多文档 + `on-profile` 把两个环境都写完，**每个环境自成一段、段内写全坐标**
（与 lms-backend 的 bootstrap.yaml 同一写法）：

```yaml
spring:
  application:
    name: md-iam
  profiles:
    active: ${SPRING_PROFILES_ACTIVE:local}
server:
  port: ${SERVER_PORT:9090}

---
spring:
  config:
    activate:
      on-profile: local
  cloud:
    nacos:
      discovery:
        enabled: false     # 本地：不连 Nacos
        server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:8848}
        namespace: ${NACOS_NAMESPACE:}
        group: ${NACOS_GROUP:DEFAULT_GROUP}
      config:
        enabled: false     # 本地也不拉配置中心
        server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:8848}
        namespace: ${NACOS_NAMESPACE:}
        group: ${NACOS_GROUP:DEFAULT_GROUP}
        file-extension: yaml

---
spring:
  config:
    activate:
      on-profile: prod
    # 拉哪个 dataId。四个服务统一：<spring.application.name>.yaml
    import: "optional:nacos:${spring.application.name}.yaml"
  cloud:
    nacos:
      discovery:
        enabled: true
        # 默认值就是集群内的 Service 名，不靠环境变量也不会去连本机
        server-addr: ${NACOS_SERVER_ADDR:nacos:8848}
        namespace: ${NACOS_NAMESPACE:}
        group: ${NACOS_GROUP:DEFAULT_GROUP}
        fail-fast: false
      config:
        enabled: true
        server-addr: ${NACOS_SERVER_ADDR:nacos:8848}
        namespace: ${NACOS_NAMESPACE:}
        group: ${NACOS_GROUP:DEFAULT_GROUP}
        file-extension: yaml
```

**为什么每个环境把坐标写全（而不是"基线段 + 各环境只写差异项"）**：单看一段就知道这个环境
连哪台 Nacos。写成差异项的话得回到上面把两段在脑子里合起来推 —— 排查时最容易看错的就是这种配置。
代价是地址抄了几份，所以每段都标了它是哪台，改的时候一眼能看出要改几处。

⚠️ 段里的 `server-addr` **默认值必须给对**（prod 给集群内 Service 名，不要留 `127.0.0.1`）：
写成本机地址、线上又漏配 `NACOS_SERVER_ADDR`，它会安静地去连本机 → 拉配置/注册失败 →
因为 `fail-fast=false` 服务照样起来。**好消息是这种降级并不安静**：实测 Nacos 不可达时
50 秒里刷了 371 行 ERROR（`Client not connected` + 堆栈），日志一眼就能看出来。
要盯的那一条是 `Failfast is false. xxx register failed...`。

⚠️ 反面：`NacosConfigDataLoader ... config[dataId=xxx.yaml] is empty` 这句 WARN
**在"配置为空"和"Nacos 连不上"两种情况下都会打**，光看它分不出是哪种 —— 要靠上面的 ERROR 行区分。

⚠️ 只认 `local` / `prod` 两个 profile。写一个没有对应段的 profile 会落到 SCA 的默认值
（尝试连 `127.0.0.1:8848`），而 fail-fast 默认 true，服务会直接起不来 —— 这是故意的：
与其静默半开，不如起不来。**新增环境必须整段照抄一份再改地址。**

| 取值 | 行为 | 用途 |
|---|---|---|
| 不设（= `local`） | Nacos 全关，读 jar 里的本地配置 | 本地开发 / 单机调试，不依赖任何中间件 |
| `prod` | 由 `bootstrap.yml` 里 `on-profile: prod` 那一段打开 Nacos | k8s 里就是它 |

**去掉这一行就是 local**，不用改镜像、不用重新打包 —— Nacos 出问题时这是最快的降级手段。

各服务在 prod 下具体发生什么，取决于它引了哪些 starter：

| 服务 | prod 下 | 说明 |
|---|---|---|
| md-iam | 注册 + 拉配置 | 拉 `md-iam.yaml` |
| md-gateway | 注册 + 拉配置 | 拉 `md-gateway.yaml`；路由 uri 已被清单覆盖成 Service DNS，不依赖注册 |
| data-platform | 注册 + 拉配置 | 拉 `data-platform.yaml` |
| agent-platform | 只拉配置 | 没引 discovery，不注册；拉 `md-agent-platform.yaml` |

四个服务拉配置这件事是**统一**的：各 `bootstrap.yml` 的 prod 段都写了
`spring.config.import: optional:nacos:<服务名>.yaml`，dataId 就是服务名。
实测（2026-09-24，连 `106.53.145.158:30848`）四份日志里都有：

```
[Nacos Config] Listening config: dataId=md-iam.yaml, group=DEFAULT_GROUP
[Nacos Config] Listening config: dataId=md-gateway.yaml, group=DEFAULT_GROUP
[Nacos Config] Listening config: dataId=data-platform.yaml, group=DEFAULT_GROUP
[Nacos Config] Listening config: dataId=md-agent-platform.yaml, group=DEFAULT_GROUP   # tenant=md-agent-platform
```

⚠️ 注意 agent-platform 的默认 namespace 是 `md-agent-platform`，**不是 public** ——
它的配置要建在那个命名空间里；另外三个默认都在 public。

⚠️ **Nacos 上这四份配置目前都还是空的**（实测 `resource not found`）。所以现在打开 prod，
拉配置这一步实际什么都没改变，还是用 jar 里的 `application.yml`。

### 打开 Nacos 的三个代价（都已经被处理，但要知道）

1. **注册失败不再拖垮启动。** 默认 `fail-fast=true` 时，Nacos 地址写错或 Nacos 没起来，
   应用会**直接启动失败退出**（实测 exit 1，不是打条 WARN 就过去），Pod 进 CrashLoopBackOff；
   Nacos 一重启，所有开了 discovery 的服务跟着挂。
   所以在 prod 段里写死了 `fail-fast: false`：Nacos 不可达只报 ERROR 日志，服务照常起。
   **要严格些就把那一行删掉**，代价是 Nacos 变成启动硬依赖。
2. **拉配置会盖住本地 `application.yml`。** 配置中心里的那份优先级更高。
   改代码里的配置却不生效时，先去 Nacos 看一眼有没有同名 dataId。
3. **但清单里的 `env` 优先级又高于 Nacos。** 这是实测出来的，直接决定"我怎么改才生效"：

   | 属性来源 | 优先级 |
   |---|---|
   | 本文件里的 `env`（`MYSQL_HOST`、`MD_IAM_ISSUER`、`MD_GATEWAY_*_URI` …） | 高 |
   | Nacos 上 `<服务名>.yaml` | 中 |
   | jar 里 `application.yml` | 低 |

   实测方法：在 `bootstrap.yml` 的 prod 段加一条 `optional:file:xxx.yml`
   （该文件写 `spring.main.banner-mode: off`）——
   只带这份文件时启动**没有**横幅（说明 import 生效）；同时再给 env
   `SPRING_MAIN_BANNER_MODE=console`，横幅**又回来了** → env 赢。

   **推论：想把某个值交给 Nacos 管（换环境不改镜像），必须先把本文件里对应的那行 env 删掉。**
   删掉之后 Nacos 那份才会生效；只改 Nacos 而 env 还在，是不会有任何反应的。

另外：`nacos:8848` 只写 8848 就够，Nacos 2.x 的客户端会自己用 `8848+1000=9848` 走 gRPC，
集群里那个 `nacos` Service 正好两个端口都开着。**如果 Service 只开了 8848，客户端会连不上。**

`NACOS_NAMESPACE` 填的是 Nacos 上的**命名空间 ID**，不是界面上显示的名字；留空 = public。
Nacos 开了鉴权的话，还要给各服务加 `NACOS_CONFIG_USERNAME` / `NACOS_CONFIG_PASSWORD`
（这四个服务的 bootstrap.yml 里目前没有这两项，匿名拉不到会走 ERROR 日志 + optional 降级）。

## 环境变量写法（全仓核查过）

Spring 的占位符语法是 `${名字:默认值}`，**一个冒号**。两条硬规则：

1. **名字只能是「大写字母 / 数字 / 下划线」。** k8s 的 env name 不允许 `.` 和 `-`。
   Spring 有套宽松匹配会把 `.` / `-` 归一成 `_` 再查一次，所以 `${NACOS.SERVER-ADDR:x}`
   这种写法**碰巧也能被 `NACOS_SERVER_ADDR` 覆盖**（实测确认），但没人看得懂，别这么写。
2. **不要用 shell 的 `${名字:-默认值}`。** Spring 会把冒号后面整段当默认值，
   那个 `-` 会**留在默认值里**：`${ES_PASSWORD:-abc}` 在环境变量没设时取到的是 `-abc`。

全仓 14 个配置文件、144 个环境变量占位符核查了一遍，改掉 4 处：

| 位置 | 原来 | 改成 | 性质 |
|---|---|---|---|
| agent-platform `bootstrap.yml` | `${NACOS.SERVER-ADDR:...}` | `${NACOS_SERVER_ADDR:...}` | 写法怪，靠宽松匹配才生效 |
| agent-platform `bootstrap.yml` | `${NACOS_NS:...}` | `${NACOS_NAMESPACE:${NACOS_NS:...}}` | 与其他三个服务统一名字 |
| agent-platform `application.yml` | `${NACOS_CONFIG_USERANME:nacos}` | `${NACOS_CONFIG_USERNAME:nacos}` | **真 bug**：拼错，设了正确名字也不生效 |
| agent-platform `application.yml` | `${ES_PASSWORD:-xxx}` | `${ES_PASSWORD:xxx}` | **真 bug**：默认密码会多一个前导减号 |

`NACOS_NAMESPACE` 那处是嵌套写法，实测四种场景都对：两个都不设 → `md-agent-platform`；
只设 `NACOS_NS` → 用它的值；只设 `NACOS_NAMESPACE` → 用它的值；`ES_PASSWORD` 有值时正常覆盖默认。
**所以集群里那个还没更新的 Deployment 继续跑没有任何影响**，但建议把 `NACOS_NS` 换成
`NACOS_NAMESPACE`（见 `40-md-agent-platform.yaml`），全部换完就能把兼容那层删掉。

⚠️ `ES_PASSWORD` 那条需要你确认：原来的 `:-` 大概率是从 shell 抄过来的，
默认值统一使用环境变量注入，不在仓库中保存真实 ES 密码。
如果 ES 上 `elastic` 用户的密码确实以 `-` 开头，仍需使用 Spring 的 `${ES_PASSWORD:默认值}`
语法并确认默认值来源，不能使用 shell 的 `${ES_PASSWORD:-默认值}` 语法。
## 三处必须逐字相同

`MD_IAM_ISSUER` 在 `10-md-iam.yaml`、`20-md-gateway.yaml`、`30-data-platform.yaml` 里
必须完全一致。iam 用它签 `iss`，另外两个用它校验（不只是网关，starter 里也校验）——
对不上就是**所有票都验不过、全站 401**。

`MD_IAM_INTERNAL_TOKEN` 在 `10-md-iam.yaml` 与 `20-md-gateway.yaml` 里必须一致。
对不上的表现很隐蔽：网关拉不到"作废票快照"，**登出之后旧票还能继续用**，
而且只在网关的 WARN 日志里出现，页面上看不出异常。生产请换成 `openssl rand -hex 24`。

## 探针为什么有两种写法

- `10-md-iam` / `20-md-gateway`：**没有引 actuator**，`/actuator/health` 实测是 404，
  所以只能用 `tcpSocket`。写成 `httpGet` 会拿到 404，k8s 当失败处理，直接 CrashLoopBackOff。
- `30-data-platform`：引了 actuator，用 `httpGet`，但**路径必须带 context-path** ——
  实测 `/actuator/health` 是 404、`/data-platform/actuator/health` 才是 200。

## 镜像

沿用 agent-platform 的命名方式（`md-agent-bootstrap:v0.8` = 模块目录名 + 版本）：

| 服务 | 镜像 | 运行模块 |
|---|---|---|
| md-iam | `md-iam:v0.1` | `md-iam` |
| md-gateway | `md-gateway:v0.1` | `md-gateway` |
| data-platform | `md-data-bootstrap:v0.1` | `data-platform/md-data-bootstrap` |
| agent-platform | `md-agent-bootstrap:v0.8` | `agent-platform/md-agent-bootstrap` |

三个仓库都还没有 Dockerfile，需要先补上（`mvn -DskipTests package` 之后跑 Boot 的可执行 jar）。

## 部署前要准备的

1. 库里先建好 `md_iam` 与 `md-data-platform`（MySQL 上现在还没有 `md_iam` 的表结构，
   要跑 `docs/database/iam/md_iam.sql`）。
2. `00-md-platform-secret.yaml`（由示例文件复制）：`iam-internal-token` 换成随机串；`mysql-password` 换成现场密码。
3. `10-md-iam.yaml`：`hostPath` 的 `/opt/jinran/data/md-iam/keys` 在节点上要可写
   （容器内对应 `/opt/md-iam/keys`，非 root 用户跑的话要对应用户有写权限）。
4. 入口 nginx 指向 `<节点IP>:30909`，并保留原来那套代理前缀。

## 还没做完的

- `personnel-platform` 这个服务还不存在，`/personnel-platform/**` 目前 503。
- agent-platform 还没接 `md-security-spring-boot-starter`：网关会校验平台准入并转发，
  但它自己没有 `@PreAuthorize` 的细粒度授权。而且它的接口都在根路径，网关转过去的
  `/agent-platform/xxx` 需要它自己有对应 controller。
- Nacos 如果开了鉴权，四个服务的 `bootstrap.yml` 里都还缺 `NACOS_CONFIG_USERNAME` /
  `NACOS_CONFIG_PASSWORD`（agent-platform 的 application.yml 里有 `${NACOS_CONFIG_USERNAME:nacos}`，
  但 bootstrap 这一层没有）。现象是 prod 下注册/拉配置报 403，日志里能看到，服务本身还能起。
- 入口 nginx 的 `/agent-platform/**` 目前转到 `http://md-agent-platform:9091`，
  需要 agent-platform 自己有对应的 controller 才能通（它的接口现在都在根路径）。
