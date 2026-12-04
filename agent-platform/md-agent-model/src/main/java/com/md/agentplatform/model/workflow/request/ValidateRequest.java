package com.md.agentplatform.model.workflow.request;

import com.md.agentplatform.model.workflow.model.WorkflowSpec;

/** 工作流校验请求；spec 为空时校验库内草稿。 */
public record ValidateRequest(WorkflowSpec spec) {
}
