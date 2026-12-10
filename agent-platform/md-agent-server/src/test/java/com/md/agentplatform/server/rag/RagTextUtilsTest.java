package com.md.agentplatform.server.rag;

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
        assertTrue(chunks.get(1).contains("..."));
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
}
