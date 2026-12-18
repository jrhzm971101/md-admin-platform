package com.md.agentplatform.server.rag;

/**
 * 原生视频视觉理解边界。实现直接接收短期可访问的视频地址，不要求本机解码视频。
 */
public interface RagVideoAnalyzer {

    RagVideoAnalysis analyzeVideo(String signedVideoUrl, String context);

    record RagVideoAnalysis(String caption, String timeline, String ocrText) {
        public String searchableText() {
            StringBuilder text = new StringBuilder();
            append(text, "视频描述：", caption);
            append(text, "时间线：", timeline);
            append(text, "画面/字幕 OCR：", ocrText);
            return text.toString();
        }

        private static void append(StringBuilder target, String label, String value) {
            if (value == null || value.isBlank()) {
                return;
            }
            if (!target.isEmpty()) {
                target.append('\n');
            }
            target.append(label).append(value.trim());
        }
    }
}
