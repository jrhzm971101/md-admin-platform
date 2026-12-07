package com.md.agentplatform.server.workspace;

import lombok.Getter;
import lombok.Setter;

/** {@code md_agent_run} 按会话聚合后的只读映射行。 */
@Getter
@Setter
public class WorkspaceRuntimeSessionRow {

    private String sessionId;
    private String userId;
    private long runs;
    private long lastActiveMs;
}
