package com.md.agentplatform.server.tools;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本清洗工具（裁剪自原 AiTool，仅保留检索所需的 cleanText 及私有辅助）。
 */
public class AiTool {

    private AiTool() {
    }

    /**
     * 文档切片文本清洗。
     */
    public static String cleanText(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }

        String cleanedDoc = text;
        cleanedDoc = cleanedDoc.replaceAll(
                "[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F-\\x9F"
                        + "\\u00AD\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF]",
                "");

        // 保护代码块：先占位，避免清洗规则破坏代码内容
        List<String> codeBlocks = new ArrayList<>();
        java.util.regex.Matcher codeMatcher = java.util.regex.Pattern.compile("(?s)```(.*?)```").matcher(cleanedDoc);
        StringBuffer sb = new StringBuffer();
        while (codeMatcher.find()) {
            // 占位符不能包含 Markdown 下划线语法，否则 removeMarkdownMark 会把占位符本身改坏。
            String placeholder = "%%RAGCODEBLOCK" + codeBlocks.size() + "%%";
            codeBlocks.add(codeMatcher.group(1).trim());
            codeMatcher.appendReplacement(sb, placeholder);
        }
        codeMatcher.appendTail(sb);
        cleanedDoc = sb.toString();

        cleanedDoc = removeHtmlMark(cleanedDoc);
        cleanedDoc = removeMarkdownMark(cleanedDoc);
        cleanedDoc = removeUselessSymbols(cleanedDoc);
        cleanedDoc = normalizePunctuation(cleanedDoc);
        cleanedDoc = removeDecorativeLines(cleanedDoc);
        cleanedDoc = standardizeWhitespaceForNonCode(cleanedDoc);

        for (int i = 0; i < codeBlocks.size(); i++) {
            String code = codeBlocks.get(i);
            code = code.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F-\\x9F]", "");
            code = code.replaceAll("[\n\r]{3,}", "\n\n");
            cleanedDoc = cleanedDoc.replace("%%RAGCODEBLOCK" + i + "%%", "\n" + code + "\n");
        }

        return cleanedDoc;
    }

    private static String removeHtmlMark(String doc) {
        return doc.replaceAll("<[^>]+>", "")
                .replaceAll("&nbsp;", " ")
                .replaceAll("&amp;", "&")
                .replaceAll("&lt;", "<")
                .replaceAll("&gt;", ">");
    }

    private static String removeMarkdownMark(String doc) {
        String mdCleaned = doc;
        mdCleaned = mdCleaned.replaceAll("(?s)```.*?```", "");
        mdCleaned = mdCleaned.replaceAll("`", "");
        mdCleaned = mdCleaned.replaceAll("(?m)^#{1,6}\\s*", "");
        mdCleaned = mdCleaned.replaceAll("(\\*{1,2})(.*?)\\1", "$2");
        mdCleaned = mdCleaned.replaceAll("(_{1,2})(.*?)\\1", "$2");
        mdCleaned = mdCleaned.replaceAll("\\[(.*?)\\]\\([^)]*\\)", "$1");
        return mdCleaned;
    }

    private static String removeUselessSymbols(String doc) {
        return doc.replaceAll(
                "[^a-zA-Z0-9\\u4e00-\\u9fa5" +
                        "\\u3002\\uff0c\\uff01\\uff1f\\uff1b\\uff1a\\u201c\\u201d\\u2018\\u2019\\uff08\\uff09\\u3001\\u2014\\u2026" +
                        ".,!?;:\"'()\\[\\]<>{}" +
                        "\\-/%+=@#_" +
                        "\\s]",
                "");
    }

    /**
     * 折叠目录点线、连续省略号和装饰符，不清理代码块。
     */
    private static String normalizePunctuation(String doc) {
        String value = doc;
        // "产品介绍........64" → "产品介绍 64"
        value = value.replaceAll(
                "(?m)(?:[.·…]{3,}|[ \\t]{6,})(?=\\d+[ \\t]*$)",
                " ");
        value = value.replaceAll("\\.{3,}", "...");
        value = value.replaceAll("…{2,}", "……");
        value = value.replaceAll("·{3,}", "··");
        value = value.replaceAll("([。！？!?；;，,])\\1+", "$1");
        value = value.replaceAll("([_=*~#])\\1{3,}", "$1");
        return value;
    }

    /**
     * 删除 PDF/PPT 导出中常见的纯点线、分隔符和页码行。
     */
    private static String removeDecorativeLines(String doc) {
        String value = doc;
        value = value.replaceAll(
                "(?im)^\\s*(?:第\\s*\\d+\\s*页(?:\\s*[/，,]?\\s*共\\s*\\d+\\s*页)?"
                        + "|page\\s+\\d+\\s*(?:of\\s+\\d+)?)\\s*$",
                "");
        value = value.replaceAll(
                "(?m)^[\\s.·…•_=*~#+\\-]{1,}$",
                "");
        return value;
    }

    private static String standardizeWhitespaceForNonCode(String doc) {
        doc = doc.replaceAll("[\\t\\x0B\\f\\u00A0\\u3000]+", " ");
        doc = doc.replaceAll("(?m)^[ ]+", "").replaceAll("(?m)[ ]+$", "");
        doc = doc.replaceAll("\n{3,}", "\n\n");
        return doc.strip();
    }
}
