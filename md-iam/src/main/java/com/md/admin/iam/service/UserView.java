package com.md.admin.iam.service;

import java.time.LocalDateTime;

/** 对外视图（不暴露口令）。 */
public record UserView(
        Long id,
        String username,
        String displayName,
        String role,
        int status,
        LocalDateTime createdAt) {

    public static UserView of(User u, LocalDateTime createdAt) {
        return new UserView(u.id(), u.username(), u.displayName(), u.role(), u.status(), createdAt);
    }
}
