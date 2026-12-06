package com.md.agentplatform.model.workspace.response;

import lombok.Getter;
import lombok.Setter;

/** {@code md_workspace_config_file} 的映射行。 */
@Getter
@Setter
public class WorkspaceConfigFileRow {

    private String agentName;
    private String scopeType;
    private String scopeId;
    private String logicalPath;
    private String objectKey;
    private Long revision;
    private Long entityVersion;
    private String etag;
    private String sha256;
    private Long sizeBytes;
    private String contentType;
    private Boolean deleted;
    private String createdBy;
    private String updatedBy;
    private Long createdAtMs;
    private Long updatedAtMs;
}
