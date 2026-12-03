package com.md.admin.iam.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("user_platform")
public class UserPlatformEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String platform;
    private String role;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
