package com.md.agentplatform.model.workspace.response;

import lombok.Getter;
import lombok.Setter;

/** {@code md_workspace_config_version} 的映射行。 */
@Getter
@Setter
public class WorkspaceConfigVersionRow {

    private String versionId;
    private String agentName;
    private String scopeType;
    private String scopeId;
    private String logicalPath;
    private Long revision;
    private Long entityVersion;
    private String action;
    private String objectKey;
    private String etag;
    private String sha256;
    private Long sizeBytes;
    private String changeNote;
    private String createdBy;
    private Long createdAtMs;
}
