package com.md.agentplatform.server.controlplane.store.entity;

import lombok.Getter;
import lombok.Setter;

/** {@code md_role_user}：用户与 Agent 数据角色绑定。 */
@Getter
@Setter
public class DataRoleUserEntity {

    private String roleKey;

    private Long userId;

    private Long createdAtMs;

    private String createdBy;
}
