package com.md.agentplatform.server.controlplane.store.entity;

import lombok.Getter;
import lombok.Setter;

/** {@code md_role_permission}：数据角色到业务资源的访问关系。 */
@Getter
@Setter
public class DataRoleResourceEntity {

    private String roleKey;

    /** AGENT / PROMPT / TOOL。 */
    private String resourceType;

    private String resourceKey;
}
