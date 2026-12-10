package com.md.agentplatform.server.tool.xxljob;

import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 外部 XXL-Job 管理工具必须保留；它们与平台内部 Quartz 调度相互独立。
 */
class XxlJobToolRegistrationTest {

    @Test
    void externalXxlJobManagementToolsRemainRegistered() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new Login());
        toolkit.registerTool(new SelectAllExecutor());
        toolkit.registerTool(new SelectJobByExecutor());
        toolkit.registerTool(new AddExecutor());
        toolkit.registerTool(new AddJob());

        assertNotNull(toolkit.getTool("xxl-job-login"));
        assertNotNull(toolkit.getTool("select-all-executor"));
        assertNotNull(toolkit.getTool("select-job-by-executor"));
        assertNotNull(toolkit.getTool("add-executor"));
        assertNotNull(toolkit.getTool("add-job"));
    }
}
