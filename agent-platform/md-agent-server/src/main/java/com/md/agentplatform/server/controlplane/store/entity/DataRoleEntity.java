package com.md.agentplatform.server.controlplane.store.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * Agent 本地数据角色。
 *
 * <p>与 IAM 平台角色分离：平台角色决定用户能否进入 Agent 平台以及菜单可见性；
 * 本表定义角色可访问哪些 Agent、Prompt 和 Tool。
 */
@Getter
@Setter
@TableName("md_role")
public class DataRoleEntity {

    @TableId(value = "role_key", type = IdType.INPUT)
    private String roleKey;

    private String displayName;

    private String description;

    private Boolean enabled;

    private Long createdAtMs;

    private Long updatedAtMs;

    private String createdBy;

    private String updatedBy;
}
