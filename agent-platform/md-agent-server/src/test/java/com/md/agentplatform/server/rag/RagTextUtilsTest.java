package com.md.agentplatform.server.rag;

import com.md.agentplatform.server.tools.AiTool;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RagTextUtilsTest {

    @Test
    void splitKeepsChunksWithinLimitAndAddsOverlap() {
        String text = ("第一段内容。".repeat(30)) + "\n\n" + ("第二段内容。".repeat(30));

        List<String> chunks = RagTextUtils.splitText(text, 200, 40);

        assertTrue(chunks.size() > 1);
        assertFalse(chunks.getFirst().isBlank());
        assertFalse(chunks.get(1).contains("\n...\n"));
    }

    @Test
    void stableIdIsDeterministicAndUserScoped() {
        String first = RagTextUtils.stableDocumentId("upload", "u1", "a.pdf");
        String same = RagTextUtils.stableDocumentId("upload", "u1", "a.pdf");
        String otherUser = RagTextUtils.stableDocumentId("upload", "u2", "a.pdf");

        assertEquals(first, same);
        assertNotEquals(first, otherUser);
    }

    @Test
    void confluenceStorageIsConvertedToSearchableText() {
        String html = "<h1>标题</h1><p>正文&nbsp;内容</p>"
                + "<ac:structured-macro ac:name=\"code\"><ac:plain-text-body>"
                + "<![CDATA[System.out.println(1);]]></ac:plain-text-body>"
                + "</ac:structured-macro>";

        String text = RagTextUtils.confluenceHtmlToText(html);

        assertTrue(text.contains("标题"));
        assertTrue(text.contains("正文 内容"));
        assertTrue(text.contains("System.out.println(1);"));
    }

    @Test
    void cleaningCollapsesDotLeadersAndDecorativeLines() {
        String dirty = "产品说明" + ".".repeat(25) + "64\n\n"
                + "......\n\n"
                + "第 3 页 / 共 20 页\n\n"
                + "正常内容：请阅读。。。。。";

        String cleaned = AiTool.cleanText(dirty);

        assertTrue(cleaned.contains("产品说明 64"));
        assertFalse(cleaned.contains("......"));
        assertFalse(cleaned.contains("第 3 页"));
        assertTrue(cleaned.contains("正常内容：请阅读。"));
    }

    @Test
    void cleaningPreservesCodeBlocks() {
        String text = "```\nconst dots = \"........\";\n```\n正文........结束";

        String cleaned = AiTool.cleanText(text);

        assertTrue(cleaned.contains("const dots = \"........\";"));
        assertTrue(cleaned.contains("正文...结束"));
    }

    @Test
    void lowQualityGateDropsPunctuationOnlyChunks() {
        assertTrue(RagTextUtils.isLowQualityChunk(
                "........................ 64 72 ················"));
        assertFalse(RagTextUtils.isLowQualityChunk(
                "报销流程包括提交申请、主管审批和财务复核，员工需要在十个工作日内完成材料提交。"));
    }

    @Test
    void tocLikeChunksAreDetectedByRepeatedDotLeaders() {
        assertTrue(RagTextUtils.isTocLikeChunk(
                "第一章........1\n第二章........5\n第三章........9\n第四章........12"));
        assertFalse(RagTextUtils.isTocLikeChunk(
                "项目规范仍在完善……后续会补充更多示例。"));
    }

    @Test
    void legacyChunkSuffixIsRemovedFromDocumentTitle() {
        assertEquals("platform.pdf", RagTextUtils.documentTitle(
                "platform.pdf - 片段12", "fallback"));
        assertEquals("项目规范", RagTextUtils.documentTitle(
                "", "项目规范 - 片段1"));
        assertEquals("未命名文档", RagTextUtils.documentTitle(null, null));
    }
}
