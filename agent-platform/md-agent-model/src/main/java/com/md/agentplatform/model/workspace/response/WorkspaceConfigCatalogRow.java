package com.md.agentplatform.model.workspace.response;

import lombok.Getter;
import lombok.Setter;

/** {@code md_workspace_config_catalog} 的映射行。 */
@Getter
@Setter
public class WorkspaceConfigCatalogRow {

    private String agentName;
    private String scopeType;
    private String scopeId;
    private Long revision;
    private Long fileCount;
    private Long deletedCount;
    private Long updatedAtMs;
}
