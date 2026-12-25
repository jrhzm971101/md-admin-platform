package com.md.agentplatform.server.controlplane.store;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import com.md.agentplatform.model.resource.entity.ResourceVersionEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowNodeRefEntity;
import com.md.agentplatform.model.workflow.model.WorkflowNodeType;
import com.md.agentplatform.model.workflow.model.WorkflowSpec;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ResourceVersionMapper;
import com.md.agentplatform.server.controlplane.store.mapper.WorkflowMapper;
import com.md.agentplatform.server.controlplane.store.mapper.WorkflowNodeRefMapper;
import com.md.agentplatform.server.workflow.WorkflowValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/** 工作流定义、发布引用投影的持久化实现。 */
final class WorkflowControlPlaneStore {

    private static final Logger log = LoggerFactory.getLogger(WorkflowControlPlaneStore.class);

    private final WorkflowMapper workflowMapper;
    private final WorkflowNodeRefMapper nodeRefMapper;
    private final AgentMapper agentMapper;
    private final ResourceVersionMapper versionMapper;
    private final WorkflowValidator workflowValidator;
    private final ControlPlaneSnapshotStore snapshots;

    WorkflowControlPlaneStore(
            WorkflowMapper workflowMapper,
            WorkflowNodeRefMapper nodeRefMapper,
            AgentMapper agentMapper,
            ResourceVersionMapper versionMapper,
            WorkflowValidator workflowValidator,
            ControlPlaneSnapshotStore snapshots) {
        this.workflowMapper = workflowMapper;
        this.nodeRefMapper = nodeRefMapper;
        this.agentMapper = agentMapper;
        this.versionMapper = versionMapper;
        this.workflowValidator = workflowValidator;
        this.snapshots = snapshots;
    }

    List<WorkflowEntity> list() {
        return workflowMapper.selectList(Wrappers.<WorkflowEntity>lambdaQuery()
                .orderByDesc(WorkflowEntity::getUpdatedAtMs));
    }

    WorkflowEntity find(String workflowKey) {
        return isBlank(workflowKey) ? null : workflowMapper.selectById(workflowKey.trim());
    }

    WorkflowEntity loadPublished(String workflowKey) {
        if (isBlank(workflowKey)) return null;
        WorkflowEntity row = workflowMapper.selectById(workflowKey.trim());
        if (row == null || row.getPublishedVersion() == null) return null;
        ResourceVersionEntity snapshot =
                snapshots.find(ResourceType.WORKFLOW, row.getWorkflowKey(), row.getPublishedVersion());
        if (snapshot == null) {
            log.warn("工作流 {} 的已发布版本 v{} 没有快照行，按未发布处理",
                    row.getWorkflowKey(), row.getPublishedVersion());
            return null;
        }
        WorkflowEntity published = snapshots.read(snapshot, WorkflowEntity.class);
        if (published == null) return null;
        published.setWorkflowKey(row.getWorkflowKey());
        published.setPublishedVersion(row.getPublishedVersion());
        published.setPublishedAtMs(row.getPublishedAtMs());
        published.setStatus(row.getStatus());
        published.setVersion(row.getVersion());
        return published;
    }

    boolean create(WorkflowEntity workflow, String operator) {
        validateKey(workflow);
        String key = workflow.getWorkflowKey().trim();
        workflow.setWorkflowKey(key);
        if (workflowMapper.selectById(key) != null) return false;
        if (isBlank(workflow.getDisplayName())) {
            throw new ControlPlaneValidationException("工作流 " + key + " 缺少展示名 displayName");
        }
        if (workflow.getSpec() == null) workflow.setSpec(new WorkflowSpec());
        workflow.initGovernance(operator, System.currentTimeMillis());
        workflowMapper.insert(workflow);
        return true;
    }

    boolean save(WorkflowEntity workflow, String operator) {
        validateKey(workflow);
        String key = workflow.getWorkflowKey().trim();
        workflow.setWorkflowKey(key);
        WorkflowEntity current = workflowMapper.selectById(key);
        if (current == null) return false;
        if (isBlank(workflow.getDisplayName())) {
            workflow.setDisplayName(current.getDisplayName());
        }
        if (workflow.getSpec() == null) workflow.setSpec(new WorkflowSpec());
        workflow.advanceDraft(current, operator, System.currentTimeMillis());
        workflowMapper.deleteById(key);
        workflowMapper.insert(workflow);
        return true;
    }

    void delete(String workflowKey) {
        if (isBlank(workflowKey)) return;
        String key = workflowKey.trim();
        workflowMapper.deleteById(key);
        nodeRefMapper.deleteByWorkflow(key);
        versionMapper.delete(Wrappers.<ResourceVersionEntity>lambdaQuery()
                .eq(ResourceVersionEntity::getResourceType, ResourceType.WORKFLOW.name())
                .eq(ResourceVersionEntity::getResourceName, key));
    }

    List<String> findReferencing(String agentName) {
        return isBlank(agentName)
                ? List.of()
                : nodeRefMapper.findWorkflowKeysByAgent(agentName.trim());
    }

    List<String> check(WorkflowSpec spec) {
        return workflowValidator.check(spec, this::agentExists);
    }

    void validateForPublish(WorkflowEntity workflow) {
        workflowValidator.validate(workflow.getSpec(), this::agentExists);
    }

    void projectNodeRefs(WorkflowEntity workflow) {
        int revision = workflow.getVersion() == null ? 1 : workflow.getVersion();
        nodeRefMapper.deleteByWorkflowRevision(workflow.getWorkflowKey(), revision);
        for (WorkflowSpec.WorkflowNode node : workflow.getSpec().nodesOrEmpty()) {
            if (node == null || isBlank(node.getAgentId())) continue;
            WorkflowNodeType nodeType;
            try {
                nodeType = WorkflowNodeType.fromSpec(node.getType());
            } catch (ControlPlaneValidationException error) {
                continue;
            }
            if (nodeType != WorkflowNodeType.AGENT) continue;
            WorkflowNodeRefEntity ref = new WorkflowNodeRefEntity();
            ref.setWorkflowKey(workflow.getWorkflowKey());
            ref.setRevision(revision);
            ref.setNodeKey(node.keyOrEmpty());
            ref.setNodeType(nodeType.name());
            ref.setRefType(WorkflowNodeRefEntity.REF_AGENT);
            ref.setRefId(node.getAgentId().trim());
            nodeRefMapper.insert(ref);
        }
    }

    private boolean agentExists(String agentName) {
        return !isBlank(agentName) && agentMapper.selectById(agentName.trim()) != null;
    }

    private static void validateKey(WorkflowEntity workflow) {
        if (workflow == null || isBlank(workflow.getWorkflowKey())) {
            throw new ControlPlaneValidationException("工作流缺少 workflow_key");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
