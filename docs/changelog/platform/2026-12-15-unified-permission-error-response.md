# 权限失败统一 HTTP 响应

日期：2026-12-15

## 问题

权限校验失败来源较多：

- 网关 JWT 校验与平台准入；
- Agent 平台权限过滤器；
- `@PreAuthorize` 方法级权限；
- 数据资源授权；
- 服务层显式 401/403。

部分失败此前使用 Spring Security 默认空响应，前端只能显示“请求失败 (403)”；
方法安全抛出的包装异常也可能进入默认异常链，被展示成系统错误。

## 统一响应

### 401

```json
{
  "error": "未登录或登录已过期，请重新登录",
  "code": "AUTHENTICATION_REQUIRED"
}
```

用于未登录、访问票失效、签名错误等情况。

### 403

```json
{
  "error": "无权限执行该操作",
  "code": "ACCESS_DENIED"
}
```

更具体的权限失败保留自身 code：

| 场景 | code | error |
|---|---|---|
| 缺少 Agent 平台权限 | `PLATFORM_PERMISSION_DENIED` | 无权限执行该操作（缺少权限：agent:manage） |
| 缺少资源授权 | `RESOURCE_ACCESS_DENIED` | 没有资源访问权限：AGENT/xxx |
| 缺少平台准入 | `PLATFORM_ACCESS_DENIED` | 无权限访问该平台，请联系管理员授权 |

## 覆盖位置

- `md-gateway` 的认证失败与平台准入失败处理器；
- `md-security-webflux-spring-boot-starter` 的默认认证/拒绝处理器；
- Agent 平台 `PlatformPermissionWebFilter`；
- Agent 平台 `ControlPlaneExceptionHandler`，包括 `AccessDeniedException`、
  `ResourceAuthorizationException`、401/403 `ResponseStatusException`；
- Controller 方法安全包装异常会沿 cause 链解包，保留具体缺失资源或权限。

## 前端兜底

Agent 前端在没有响应 body 时按状态码兜底：

- 401：未登录或登录已过期，请重新登录；
- 403：无权限执行该操作。

有后端 JSON `error` 时继续优先展示后端给出的具体原因。
