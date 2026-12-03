package com.md.admin.common.web.util;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public class WebUtils {
    public static final String HEADER_USER_ID = "X-User-Id";
    public static final String HEADER_USER_NAME = "X-User-Name";
    public static final String HEADER_GLOBAL_ROLE = "X-Global-Role";
    public static final String HEADER_PLATFORM_CODE = "X-Platform-Code";
    public static final String HEADER_TRACE_ID = "X-Trace-Id";

    public static HttpServletRequest getRequest() {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attributes != null ? attributes.getRequest() : null;
    }

    public static Long getCurrentUserId() {
        HttpServletRequest request = getRequest();
        if (request == null) return null;
        String userId = request.getHeader(HEADER_USER_ID);
        return userId != null ? Long.parseLong(userId) : null;
    }

    public static String getCurrentUserName() {
        HttpServletRequest request = getRequest();
        return request != null ? request.getHeader(HEADER_USER_NAME) : null;
    }

    public static String getCurrentGlobalRole() {
        HttpServletRequest request = getRequest();
        return request != null ? request.getHeader(HEADER_GLOBAL_ROLE) : null;
    }

    public static String getCurrentPlatformCode() {
        HttpServletRequest request = getRequest();
        return request != null ? request.getHeader(HEADER_PLATFORM_CODE) : null;
    }
}
