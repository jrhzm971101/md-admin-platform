package com.md.admin.iam.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("iam_permission")
public class IamPermissionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String platform;
    private String code;
    private String name;
    private String type;
    private Long parentId;
    private Integer sort;
    private Integer status;
    private Integer builtIn;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
