package com.md.admin.iam.api.dto;

import lombok.Data;
import java.util.List;

@Data
public class UserInfoDTO {
    private Long userId;
    private String username;
    private String displayName;
    private String avatar;
    private String globalRole;
    private List<String> platforms;
}
