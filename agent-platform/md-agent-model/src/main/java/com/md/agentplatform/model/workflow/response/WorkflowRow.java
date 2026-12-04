package com.md.agentplatform.model.workflow.response;

import com.md.agentplatform.model.workflow.entity.WorkflowEntity;
import com.md.agentplatform.model.workflow.model.WorkflowSpec;

/** 工作流列表行。 */
public record WorkflowRow(
        String workflowKey,
        String displayName,
        String description,
        String status,
        Integer version,
        Integer publishedVersion,
        Long publishedAtMs,
        Long updatedAtMs,
        int nodeCount,
        int edgeCount) {

    public static WorkflowRow of(WorkflowEntity entity) {
        WorkflowSpec spec = entity.getSpec();
        return new WorkflowRow(
                entity.getWorkflowKey(),
                entity.getDisplayName(),
                entity.getDescription(),
                entity.getStatus(),
                entity.getVersion(),
                entity.getPublishedVersion(),
                entity.getPublishedAtMs(),
                entity.getUpdatedAtMs(),
                spec == null ? 0 : spec.nodesOrEmpty().size(),
                spec == null ? 0 : spec.edgesOrEmpty().size());
    }
}
