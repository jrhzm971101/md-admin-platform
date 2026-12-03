# md-security-webflux-spring-boot-starter

基于 Spring WebFlux 的 md-iam JWT resource-server starter，不依赖 Spring MVC。

## 能力

- 校验 md-iam 签发的 RS256 JWT。
- 映射全局角色 `role` 为 `ROLE_*`。
- 映射当前平台角色：
  - `platform_roles` 兼容单角色；
  - `platform_role_codes` 支持多角色。
- 映射当前平台权限 `platform_permissions`，可直接用于
  `@PreAuthorize("hasAuthority('approval:review')")`。
- 提供响应式 `@CurrentUser` 参数注入。
- 提供 `ReactiveSecurityUtils` 响应式当前用户工具。
- `md.security.enabled=false` 时注册全放行过滤链，供本地调试。

## 配置

```yaml
md:
  security:
    enabled: true
    jwks-uri: http://md-iam:9090/auth/jwks
    issuer: http://md-iam:9090
    platform-code: agent
    permit-all:
      - /actuator/health
      - /error
```

## 使用

```java
@PostMapping("/chat")
public Flux<ServerSentEvent<String>> chat(
        @RequestBody ChatRequest request,
        @CurrentUser CurrentUserView user) {
    return service.chat(request.message(), user.userId());
}
```

```java
@PreAuthorize("hasAuthority('approval:review')")
@PostMapping("/approvals/{id}/decision")
public Mono<Void> decide(@PathVariable String id) {
    // ...
}
```
