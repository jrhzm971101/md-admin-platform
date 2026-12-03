package com.md.admin.iam.service;

import com.md.admin.common.core.exception.BizException;
import com.md.admin.iam.config.IamProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginThrottleServiceTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-01-01T08:00:00Z"), ZoneOffset.UTC);

    private IamProperties props;
    private LoginThrottleService throttle;

    @BeforeEach
    void setUp() {
        props = new IamProperties();
        props.getLogin().setMaxFailures(3);
        props.getLogin().setLockSeconds(600);
        props.getLogin().setIpMaxPerMinute(100);
        throttle = new LoginThrottleService(props, FIXED);
    }

    @Test
    void 连续失败到阈值后账号被锁定() {
        throttle.recordFailure("tanghu", "1.1.1.1");
        throttle.recordFailure("tanghu", "1.1.1.1");
        assertDoesNotThrow(() -> throttle.checkAllowed("tanghu", "1.1.1.1"), "还没到阈值不该锁");

        throttle.recordFailure("tanghu", "1.1.1.1");
        BizException e = assertThrows(BizException.class, () -> throttle.checkAllowed("tanghu", "1.1.1.1"));

        assertEquals(LoginThrottleService.TOO_MANY_REQUESTS, e.getCode());
        assertTrue(e.getMessage().contains("锁定"));
    }

    @Test
    void 锁定只影响被猜的那个账号() {
        for (int i = 0; i < 3; i++) {
            throttle.recordFailure("tanghu", "1.1.1.1");
        }

        assertThrows(BizException.class, () -> throttle.checkAllowed("tanghu", "1.1.1.1"));
        assertDoesNotThrow(() -> throttle.checkAllowed("wang.fang", "1.1.1.1"));
    }

    @Test
    void 登录成功会清掉失败计数() {
        throttle.recordFailure("tanghu", "1.1.1.1");
        throttle.recordFailure("tanghu", "1.1.1.1");
        throttle.recordSuccess("tanghu", "1.1.1.1");

        // 计数已清零，再错两次不该锁（阈值是 3）。
        throttle.recordFailure("tanghu", "1.1.1.1");
        throttle.recordFailure("tanghu", "1.1.1.1");
        assertDoesNotThrow(() -> throttle.checkAllowed("tanghu", "1.1.1.1"));
    }

    /**
     * 按账号锁防的是"盯着一个账号猜"，按 IP 限速防的是"一个字典横扫所有账号"——
     * 后者每个账号只错一两次，只看账号根本锁不住。
     */
    @Test
    void 同一ip的尝试次数超过上限也会被拒() {
        props.getLogin().setIpMaxPerMinute(3);
        throttle = new LoginThrottleService(props, FIXED);

        throttle.recordFailure("u1", "9.9.9.9");
        throttle.recordFailure("u2", "9.9.9.9");
        throttle.recordFailure("u3", "9.9.9.9");

        BizException e = assertThrows(BizException.class, () -> throttle.checkAllowed("u4", "9.9.9.9"));
        assertEquals(LoginThrottleService.TOO_MANY_REQUESTS, e.getCode());
        assertDoesNotThrow(() -> throttle.checkAllowed("u4", "8.8.8.8"), "别的 IP 不该受影响");
    }

    @Test
    void 密码错时用户名大小写不同视为同一个账号() {
        throttle.recordFailure("TangHu", "1.1.1.1");
        throttle.recordFailure("tanghu", "1.1.1.1");
        throttle.recordFailure("TANGHU", "1.1.1.1");

        assertThrows(BizException.class, () -> throttle.checkAllowed("tanghu", "1.1.1.1"));
    }
}
