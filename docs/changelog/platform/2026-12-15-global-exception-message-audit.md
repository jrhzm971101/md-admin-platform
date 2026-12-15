# 全局异常报错规范化审计

日期：2026-12-15

## 审计结论

系统性检查了：

- `md-common-core` 的 `BizException / ResultCode`
- `md-iam` 全局限定异常处理
- `md-gateway` 认证、准入、路由与上游异常
- `md-security-webflux-spring-boot-starter`
- `agent-platform`
- `data-platform`
- `personnel-platform`

主要问题是部分客户端错误会落入通用 500，且未知异常只给出统一“系统错误”，丢失了可安全展示的根因。

## 统一原则

1. 参数、格式、权限、资源不存在、冲突等可预期错误不使用通用 500；
2. 响应保留具体、可执行的业务原因；
3. 未知异常完整堆栈只进服务端日志，响应返回截断后的单行根因摘要，不返回堆栈；
4. 上游服务或数据源失败使用 502/503，不伪装成平台内部错误。

## 各服务调整

### Agent 平台

`ControlPlaneExceptionHandler` 新增：

- `IllegalArgumentException` → 400，保留具体参数原因；
- `ServerWebInputException` → 400，提示请求格式不正确；
- `MethodNotAllowedException` → 405；
- `NoResourceFoundException` → 404；
- `DataIntegrityViolationException` → 409，提示数据冲突；
- `AccessDeniedException` → 403；
- 未知 `Exception` → 500，返回“系统内部错误：{根因摘要}”。

### IAM

`GlobalExceptionHandler` 增加参数错误、请求格式错误、权限不足、数据冲突、404、405、显式状态异常的处理。
未知异常从固定“系统内部错误”调整为“系统内部错误：{根因摘要}”。

### 数据平台

- `MagicPayloadException` → 502，保留上游响应契约错误；
- `AccessDeniedException` → 403；
- 未知异常 → 500，并返回截断后的根因摘要；
- 原有的 404、405、400、409 映射保持不变。

### 网关

新增 `GatewayErrorWebExceptionHandler`：

- 路由不存在 → 404；
- 上游不可达、DNS 或超时 → 503；
- 其他网关异常 → 500 + 根因摘要；
- 安全认证与准入失败继续由专用 handler 输出 401/403 JSON。

### Security Starter

统一提供 JSON 401/403 响应，供 IAM、Data、Personnel 和 Agent 复用。

## 前端兜底

Portal、Agent、Data、Personnel 四个前端在响应体为空时：

- 401 → 未登录或登录已过期，请重新登录；
- 403 → 无权限执行该操作；
- 其他状态 → 请求失败 (status)。

后端返回 `error` / `msg` / `message` 时，始终优先展示后端的具体原因。
