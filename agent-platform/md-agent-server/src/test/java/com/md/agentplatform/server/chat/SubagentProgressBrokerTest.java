package com.md.agentplatform.server.chat;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SubagentProgressBrokerTest {

    @Test
    void 只向对应父run推送子Agent进度摘要() {
        SubagentProgressBroker broker = new SubagentProgressBroker();
        List<SubagentProgressBroker.ChildProgress> received = new CopyOnWriteArrayList<>();
        broker.stream("run-parent").subscribe(received::add);
        List<SubagentProgressBroker.ToolAction> actions = new CopyOnWriteArrayList<>();
        broker.toolActions("run-parent").subscribe(actions::add);

        SubagentProgressBroker.ChildProgress progress = new SubagentProgressBroker.ChildProgress(
                "run-parent", "workwx_doc_agent", 5, "tool",
                "smartsheet_records_delete", "删除旧数据", "BUSINESS_ERROR", 1000L);
        broker.publish(progress);
        broker.publish(new SubagentProgressBroker.ChildProgress(
                "run-other", "other_agent", 1, "thinking",
                "", "", "running", 1001L));
        SubagentProgressBroker.ToolAction action = new SubagentProgressBroker.ToolAction(
                "run-parent", "call-1", "execute", "执行命令：docker ps", 1002L);
        broker.publishToolAction(action);

        assertEquals(List.of(progress), received);
        assertEquals(List.of(action), actions);
        broker.complete("run-parent");
    }
}
