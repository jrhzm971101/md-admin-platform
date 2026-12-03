package com.md.admin.iam.api.dto;

import lombok.Data;

@Data
public class PlatformPermissionDTO {
    private Boolean hasPermission;
    private String platformRole;
}
