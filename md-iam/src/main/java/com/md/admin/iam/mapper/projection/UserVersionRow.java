package com.md.admin.iam.mapper.projection;

import lombok.Data;

@Data
public class UserVersionRow {
    private Long userId;
    private Integer version;
}
