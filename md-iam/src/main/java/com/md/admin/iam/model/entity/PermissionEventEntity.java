package com.md.admin.iam.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("permission_event")
public class PermissionEventEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Integer version;
    private LocalDateTime changedAt;
}
