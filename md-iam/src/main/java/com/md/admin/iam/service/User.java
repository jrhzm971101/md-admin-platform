package com.md.admin.iam.service;

/** 平台用户（含口令散列，仅服务内部使用）。 */
public record User(
        Long id,
        String username,
        String passwordHash,
        String displayName,
        String role,
        int status,
        int permissionVersion) {

    public boolean enabled() {
        return status == 1;
    }
}
