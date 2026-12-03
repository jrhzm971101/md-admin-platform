package com.md.admin.iam.controller;

import com.md.admin.common.core.api.R;
import com.md.admin.common.core.api.ResultCode;
import com.md.admin.common.core.exception.BizException;
import com.md.admin.iam.config.IamProperties;
import com.md.admin.iam.service.LoginService;
import com.md.admin.iam.service.LoginThrottleService;
import com.md.admin.iam.service.RefreshTokenService;
import com.md.admin.iam.service.TokenRevocationService;
import com.md.admin.iam.service.User;
import com.md.admin.iam.service.UserService;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 认证与令牌端点。
 *
 * <pre>
 * POST /api/auth/login        用户名+密码 → 访问票 + 刷新票
 * POST /api/auth/refresh      刷新票 → 新访问票 + 新刷新票（旧票立即作废）
 * POST /api/auth/logout       作废当前访问票 + 刷新票（allDevices=true 则作废该用户全部刷新票）
 * GET  /api/auth/me           当前用户（需 Bearer）
 * GET  /api/auth/revocations  全量快照"作废票 + 权限版本"（网关用，需内部令牌）
 * </pre>
 *
 * <p>登录/刷新/登出这三个端点刻意把步骤平铺在这里，而不是塞进一个 AuthService：
 * 每一步的失败语义不同（限流、口令错、票重放、账号被禁），平铺开才能一眼看出停在哪一步。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    private final LoginService loginService;
    private final RefreshTokenService refreshTokenService;
    private final TokenRevocationService revocationService;
    private final LoginThrottleService throttleService;
    private final IamProperties properties;

    public AuthController(UserService userService, PasswordEncoder passwordEncoder,
                          LoginService loginService, RefreshTokenService refreshTokenService,
                          TokenRevocationService revocationService, LoginThrottleService throttleService,
                          IamProperties properties) {
        this.userService = userService;
        this.passwordEncoder = passwordEncoder;
        this.loginService = loginService;
        this.refreshTokenService = refreshTokenService;
        this.revocationService = revocationService;
        this.throttleService = throttleService;
        this.properties = properties;
    }

    public record LoginReq(String username, String password) {
    }

    public record RefreshReq(String refreshToken) {
    }

    public record LogoutReq(String refreshToken, boolean allDevices) {
    }

    /**
     * 令牌响应。
     * 字段名 {@code token} 沿用原契约（前端已在用），刷新票与有效期是新增字段，
     * 老调用方忽略即可，不会因为多了两个字段而坏掉。
     */
    public record TokenResp(String token, String refreshToken, long expiresIn, String userId,
                            String username, String role, List<String> platforms) {
    }

    @PostMapping("/login")
    public Mono<R<TokenResp>> login(@RequestBody LoginReq req, ServerHttpRequest http) {
        return blocking(() -> {
            String ip = clientIp(http);
            throttleService.checkAllowed(req.username(), ip);

            User user = userService.findByUsername(req.username());
            String rawPassword = req.password() == null ? "" : req.password();
            if (user == null || !passwordEncoder.matches(rawPassword, user.passwordHash())) {
                throttleService.recordFailure(req.username(), ip);
                throw new BizException(ResultCode.UNAUTHORIZED.code(), "用户名或密码错误");
            }
            if (!user.enabled()) {
                throw new BizException(ResultCode.FORBIDDEN.code(), "账号已禁用，请联系管理员");
            }

            throttleService.recordSuccess(req.username(), ip);
            userService.touchLastLogin(user.id());
            LoginService.IssuedAccess access = loginService.issueAccess(user, "local");
            String refreshToken = refreshTokenService.issue(user.id(), "local");
            return R.ok(toResp(user, access, refreshToken));
        });
    }

    /** 换票：旧刷新票在这之后就无效了。客户端必须把新票覆盖保存。 */
    @PostMapping("/refresh")
    public Mono<R<TokenResp>> refresh(@RequestBody RefreshReq req) {
        return blocking(() -> {
            RefreshTokenService.Rotation rotation = refreshTokenService.rotate(req.refreshToken());

            User user = userService.findById(rotation.userId());
            if (user == null || !user.enabled()) {
                refreshTokenService.revokeAllForUser(rotation.userId(), "disabled");
                throw new BizException(ResultCode.UNAUTHORIZED.code(), "账号不可用，请重新登录");
            }
            LoginService.IssuedAccess access = loginService.issueAccess(user, rotation.authProvider());
            return R.ok(toResp(user, access, rotation.refreshToken()));
        });
    }

    /**
     * 登出。三步彼此独立，任何一步失败都不影响另外两步，所以不做事务。
     *
     * <p>访问票拉黑只对"会来看黑名单的入口"（当前是网关）立刻生效；
     * 慢一步的地方靠 30 分钟的访问票 TTL 兜底。
     */
    @PostMapping("/logout")
    public Mono<R<Void>> logout(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) LogoutReq req) {
        return blocking(() -> {
            if (req != null && req.allDevices()) {
                Long userId = currentUserId(jwt);
                if (userId != null) {
                    refreshTokenService.revokeAllForUser(userId, "logout");
                }
            } else if (req != null) {
                refreshTokenService.revoke(req.refreshToken(), "logout");
            }
            if (jwt != null) {
                revocationService.revoke(
                        jwt.getId(), Long.valueOf(jwt.getSubject()), jwt.getExpiresAt(), "logout");
            }
            return R.ok();
        });
    }

    @GetMapping("/me")
    public Mono<R<Map<String, Object>>> me(@AuthenticationPrincipal Jwt jwt) {
        Map<String, Object> claims = new LinkedHashMap<>();
        if (jwt != null) {
            claims.put("userId", jwt.getSubject());
            claims.put("username", jwt.getClaimAsString("preferred_username"));
            claims.put("displayName", jwt.getClaimAsString("display_name"));
            claims.put("role", jwt.getClaimAsString("role"));
            claims.put("platforms", jwt.getClaimAsStringList("platforms"));
            // 平台内角色 {平台编码: 角色}。和 platforms 一起用：platforms 决定门户显示哪几张卡片，
            // 这个决定"进去以后能做什么"，省得每个平台为了知道自己的角色再回查一次 iam。
            claims.put("platformRoles", jwt.getClaim("platform_roles"));
            claims.put("platformRoleCodes", jwt.getClaim("platform_role_codes"));
            claims.put("platformPermissions", jwt.getClaim("platform_permissions"));
            // Spring Security 6 的 Jwt 没有 getClaimAsInteger，只能自己从 Object 转。
            Object permissionVersion = jwt.getClaim("pv");
            claims.put("permissionVersion",
                    permissionVersion instanceof Number number ? number.intValue() : null);
            claims.put("authProvider", jwt.getClaimAsString("auth_provider"));
        }
        return Mono.just(R.ok(claims));
    }

    /**
     * 给网关的全量快照。要求内部令牌：这个端点会暴露"谁在什么时候注销过"，
     * 不该让任何能访问 iam 的人随手拉。
     */
    @GetMapping("/revocations")
    public Mono<R<TokenRevocationService.Snapshot>> revocations(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        return blocking(() -> {
            String expected = properties.getRevocation().getInternalToken();
            if (expected == null || expected.isBlank()) {
                throw new BizException(ResultCode.FORBIDDEN.code(),
                        "未配置 md.iam.revocation.internal-token，该端点不可用");
            }
            if (!expected.equals(internalToken)) {
                throw new BizException(ResultCode.FORBIDDEN.code(), "内部令牌不正确");
            }
            return R.ok(revocationService.snapshot());
        });
    }

    private static Long currentUserId(Jwt jwt) {
        if (jwt != null) {
            return Long.valueOf(jwt.getSubject());
        }
        return null;
    }

    private static TokenResp toResp(User user, LoginService.IssuedAccess access, String refreshToken) {
        return new TokenResp(access.token(), refreshToken, access.expiresIn(),
                String.valueOf(user.id()), user.username(), user.role(), access.platforms());
    }

    /**
     * 取客户端 IP 用于限流。走网关时由网关覆写 X-Forwarded-For，是可信的；
     * 直连 iam 时这个头可以伪造，绕过的是 IP 维度的限流（账号维度的锁定仍有效）。
     */
    private static String clientIp(ServerHttpRequest request) {
        String forwarded = request.getHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddress() == null
                ? "unknown" : request.getRemoteAddress().getAddress().getHostAddress();
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}
