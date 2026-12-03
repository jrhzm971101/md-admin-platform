package com.md.admin.iam.mapper.projection;

import lombok.Data;

@Data
public class MemberRow {
    private Long id;
    private String username;
    private String displayName;
    private String role;
    private Integer status;
    private String roleCodes;
    private String permissionCodes;
}
