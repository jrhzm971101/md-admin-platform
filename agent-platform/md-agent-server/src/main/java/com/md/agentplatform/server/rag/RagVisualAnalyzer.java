package com.md.agentplatform.server.rag;

/**
 * 图片 OCR 与视觉理解边界。实现可以是 Ark 视觉模型、外部 OCR 服务或混合流水线。
 */
public interface RagVisualAnalyzer {

    RagVisualAnalysis analyze(String signedImageUrl, String context);

    record RagVisualAnalysis(String caption, String ocrText) {
        public String searchableText() {
            StringBuilder text = new StringBuilder();
            if (caption != null && !caption.isBlank()) {
                text.append("视觉描述：").append(caption.trim());
            }
            if (ocrText != null && !ocrText.isBlank()) {
                if (!text.isEmpty()) {
                    text.append('\n');
                }
                text.append("OCR：").append(ocrText.trim());
            }
            return text.toString();
        }
    }
}
