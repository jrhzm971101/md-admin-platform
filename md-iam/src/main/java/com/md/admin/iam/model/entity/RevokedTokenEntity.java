package com.md.admin.iam.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("revoked_token")
public class RevokedTokenEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String jti;
    private Long userId;
    private LocalDateTime expiresAt;
    private String reason;
    private LocalDateTime revokedAt;
}
