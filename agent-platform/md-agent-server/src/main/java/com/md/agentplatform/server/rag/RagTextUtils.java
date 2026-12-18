package com.md.agentplatform.server.rag;

import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RAG 入库共用的文本、切片与稳定 ID 工具。
 */
public final class RagTextUtils {

    private static final String[] CHUNK_SEPARATORS = {
            "\n\n", "\n", "。", ". ", "；", "; ", "，", ", ", " ", ""
    };
    private static final Pattern LEGACY_CHUNK_TITLE_SUFFIX =
            Pattern.compile("\\s+-\\s*片段\\s*\\d+\\s*$");

    private RagTextUtils() {
    }

    public static String sha256(String value) {
        return sha256(value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value == null ? new byte[0] : value);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    public static String stableDocumentId(String prefix, String... parts) {
        String joined = String.join("|", parts);
        return prefix + "_" + sha256(joined).substring(0, 32);
    }

    public static String sourceKey(String location) {
        if (location == null) {
            return "";
        }
        String normalized = location.trim().replace('\\', '/');
        int query = normalized.indexOf('?');
        if (query >= 0) {
            normalized = normalized.substring(0, query);
        }
        int fragment = normalized.indexOf('#');
        if (fragment >= 0) {
            normalized = normalized.substring(0, fragment);
        }
        return normalized;
    }

    public static String fileName(String location) {
        String key = sourceKey(location);
        int slash = key.lastIndexOf('/');
        String name = slash >= 0 ? key.substring(slash + 1) : key;
        return name == null || name.isBlank() ? "document.txt" : name;
    }

    /** 兼容旧索引：文档名曾被写成 {@code 文档名 - 片段N}。 */
    public static String documentTitle(String title, String fallback) {
        String candidate = title == null ? "" : LEGACY_CHUNK_TITLE_SUFFIX
                .matcher(title.strip())
                .replaceFirst("");
        if (!candidate.isBlank()) {
            return candidate;
        }
        String alternate = fallback == null ? "" : LEGACY_CHUNK_TITLE_SUFFIX
                .matcher(fallback.strip())
                .replaceFirst("");
        return alternate.isBlank() ? "未命名文档" : alternate;
    }

    public static String extension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 ? fileName.substring(dot + 1).toLowerCase() : "";
    }

    public static String summaryFromChunks(List<String> chunks, int maxChars) {
        if (chunks == null || chunks.isEmpty() || maxChars <= 0) {
            return "";
        }
        StringBuilder summary = new StringBuilder();
        for (String chunk : chunks) {
            if (chunk == null || chunk.isBlank()) {
                continue;
            }
            String first = firstMeaningfulLine(chunk);
            if (first.isBlank()) {
                continue;
            }
            if (summary.length() > 0) {
                summary.append("；");
            }
            summary.append(first);
            if (summary.length() >= maxChars) {
                break;
            }
        }
        String value = standardClean(summary.toString());
        return value.length() <= maxChars ? value : value.substring(0, maxChars);
    }

    private static String firstMeaningfulLine(String chunk) {
        String[] lines = chunk.split("\\R");
        for (String line : lines) {
            String value = line.strip();
            if (!value.isBlank() && !value.matches("[-*#>\\s]+")) {
                return value.length() > 240 ? value.substring(0, 240) : value;
            }
        }
        String value = chunk.strip();
        return value.length() > 240 ? value.substring(0, 240) : value;
    }

    public static List<String> splitText(String text, int chunkSize, int overlap) {
        List<String> result = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return result;
        }
        int safeSize = Math.max(200, chunkSize);
        int safeOverlap = Math.max(0, Math.min(overlap, safeSize / 2));
        List<String> chunks = splitRecursive(text.strip(), safeSize, 0);
        if (chunks.size() > 1 && safeOverlap > 0) {
            for (int i = 1; i < chunks.size(); i++) {
                String previous = chunks.get(i - 1);
                String suffix = previous.length() > safeOverlap
                        ? previous.substring(previous.length() - safeOverlap)
                        : previous;
                chunks.set(i, suffix + "\n" + chunks.get(i));
            }
        }
        for (String chunk : chunks) {
            if (chunk != null && !chunk.isBlank()) {
                result.add(chunk.strip());
            }
        }
        return result;
    }

    /**
     * 低信息 Chunk 门槛。
     *
     * <p>只拦截标点/图形符号占绝对多数、有效文字很少的片段。代码块直接保留，
     * 避免 JSON、SQL、路径等正常技术文本因符号较多被误删。
     */
    public static boolean isLowQualityChunk(String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        if (text.contains("```")) {
            return false;
        }
        int meaningful = 0;
        int punctuation = 0;
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)) {
                continue;
            }
            if (Character.isLetterOrDigit(codePoint)) {
                meaningful += 1;
            } else {
                punctuation += 1;
            }
        }
        if (meaningful == 0) {
            return true;
        }
        double punctuationRatio = punctuation / (double) (meaningful + punctuation);
        return punctuationRatio > 0.85
                || (meaningful < 80 && punctuationRatio > 0.65)
                || (meaningful < 30 && punctuationRatio > 0.5);
    }

    /** 多次目录点线通常来自 PDF/PPT 目录页，不适合作为知识 Chunk。 */
    public static boolean isTocLikeChunk(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        Matcher matcher = Pattern.compile("(?:\\.{4,}|…{2,}|·{4,})").matcher(text);
        int leaders = 0;
        while (matcher.find()) {
            leaders += 1;
            if (leaders >= 4) {
                return true;
            }
        }
        return false;
    }

    private static List<String> splitRecursive(String text, int chunkSize, int level) {
        if (text.length() <= chunkSize) {
            return new ArrayList<>(List.of(text));
        }
        if (level >= CHUNK_SEPARATORS.length || CHUNK_SEPARATORS[level].isEmpty()) {
            return hardSplit(text, chunkSize);
        }
        String separator = CHUNK_SEPARATORS[level];
        String[] parts = text.split(Pattern.quote(separator), -1);
        if (parts.length <= 1) {
            return splitRecursive(text, chunkSize, level + 1);
        }

        List<String> merged = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String part : parts) {
            if (current.isEmpty()) {
                current.append(part);
            } else if (current.length() + separator.length() + part.length() <= chunkSize) {
                current.append(separator).append(part);
            } else {
                merged.add(current.toString());
                current = new StringBuilder(part);
            }
        }
        if (!current.isEmpty()) {
            merged.add(current.toString());
        }

        List<String> result = new ArrayList<>();
        for (String item : merged) {
            if (item.length() > chunkSize) {
                result.addAll(splitRecursive(item, chunkSize, level + 1));
            } else if (!item.isBlank()) {
                result.add(item);
            }
        }
        return result;
    }

    private static List<String> hardSplit(String text, int chunkSize) {
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < text.length(); start += chunkSize) {
            chunks.add(text.substring(start, Math.min(text.length(), start + chunkSize)));
        }
        return chunks;
    }

    /**
     * Confluence Storage Format 转为便于检索的纯文本，保留标题、列表和代码块语义。
     */
    public static String confluenceHtmlToText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }

        List<String> codeBlocks = new ArrayList<>();
        Matcher codeMatcher = Pattern.compile(
                "<ac:structured-macro[^>]*ac:name=\"code\"[^>]*>.*?</ac:structured-macro>",
                Pattern.DOTALL).matcher(html);
        StringBuffer protectedHtml = new StringBuffer();
        while (codeMatcher.find()) {
            String placeholder = "%%RAG_CODE_" + codeBlocks.size() + "%%";
            codeBlocks.add(codeMatcher.group());
            codeMatcher.appendReplacement(protectedHtml, Matcher.quoteReplacement(placeholder));
        }
        codeMatcher.appendTail(protectedHtml);
        String value = protectedHtml.toString();

        value = value.replaceAll(
                "<ac:structured-macro[^>]*ac:name=\"(?:toc|children|include|excerpt-include|livesearch|pagetree|search|recently-updated|widget|gallery|roadmap|timeline)[^>]*>.*?</ac:structured-macro>",
                "");
        value = value.replaceAll("<ri:page[^>]*ri:content-title=\"([^\"]*)\"[^>]*/>", "$1");
        value = value.replaceAll("<ri:attachment[^>]*ri:filename=\"([^\"]*)\"[^>]*/>", "$1");
        value = value.replaceAll("</?ac:[^>]+>", "");
        value = value.replaceAll("<ac:image[^>]*>.*?</ac:image>", "");
        value = value.replaceAll("<!\\[CDATA\\[|\\]\\]>", "");

        value = value
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</p>", "\n")
                .replaceAll("(?i)<li[^>]*>", "\n- ")
                .replaceAll("(?i)</li>", "")
                .replaceAll("(?i)<h1[^>]*>", "\n\n# ")
                .replaceAll("(?i)<h2[^>]*>", "\n\n## ")
                .replaceAll("(?i)<h3[^>]*>", "\n\n### ")
                .replaceAll("(?i)</h[1-6]>", "\n")
                .replaceAll("(?i)<t[hd][^>]*>", "")
                .replaceAll("(?i)</t[hd]>", "\t")
                .replaceAll("(?i)</tr>", "\n")
                .replaceAll("(?i)<hr\\s*/?>", "\n\n---\n\n")
                .replaceAll("(?is)<[^>]+>", "");
        value = HtmlUtils.htmlUnescape(value);

        for (int i = 0; i < codeBlocks.size(); i++) {
            String code = extractCode(codeBlocks.get(i));
            value = value.replace("%%RAG_CODE_" + i + "%%", "\n```\n" + code + "\n```\n");
        }
        return standardClean(value);
    }

    private static String extractCode(String codeMacro) {
        Matcher matcher = Pattern.compile(
                "<ac:plain-text-body><!\\[CDATA\\[(.*?)\\]\\]></ac:plain-text-body>",
                Pattern.DOTALL).matcher(codeMacro);
        if (matcher.find()) {
            return matcher.group(1).strip();
        }
        return codeMacro.replaceAll("(?s)<[^>]+>", "").strip();
    }

    public static String standardClean(String text) {
        if (text == null) {
            return "";
        }
        String value = text.replace("\r\n", "\n").replace('\r', '\n');
        value = value.replaceAll("[\\t\\x0B\\f\\u00A0\\u3000]+", " ");
        value = value.replaceAll("(?m)^[ ]+", "").replaceAll("(?m)[ ]+$", "");
        value = value.replaceAll("\n{3,}", "\n\n");
        return value.strip();
    }
}
