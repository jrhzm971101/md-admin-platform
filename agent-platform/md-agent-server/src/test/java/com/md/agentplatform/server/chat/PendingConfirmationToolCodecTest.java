package com.md.agentplatform.server.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PendingConfirmationToolCodecTest {

    @Test
    void toolCallSnapshotRoundTripsInputMetadataAndState() {
        PendingConfirmationToolCodec codec = new PendingConfirmationToolCodec(new ObjectMapper());
        ToolUseBlock original = new ToolUseBlock(
                "call-1",
                "delete_pod",
                Map.of("environment", "prod", "retries", 2),
                null,
                Map.of("source", "mcp"),
                ToolCallState.ASKING);

        List<ToolUseBlock> restored = codec.decode(codec.encode(List.of(original)));

        assertEquals(1, restored.size());
        assertEquals("call-1", restored.get(0).getId());
        assertEquals("delete_pod", restored.get(0).getName());
        assertEquals("prod", restored.get(0).getInput().get("environment"));
        assertEquals(2, restored.get(0).getInput().get("retries"));
        assertEquals("mcp", restored.get(0).getMetadata().get("source"));
        assertEquals(ToolCallState.ASKING, restored.get(0).getState());
    }
}
