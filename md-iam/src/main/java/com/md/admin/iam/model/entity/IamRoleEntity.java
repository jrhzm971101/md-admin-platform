package com.md.admin.iam.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("iam_role")
public class IamRoleEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String platform;
    private String code;
    private String name;
    private String description;
    private Integer builtIn;
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
