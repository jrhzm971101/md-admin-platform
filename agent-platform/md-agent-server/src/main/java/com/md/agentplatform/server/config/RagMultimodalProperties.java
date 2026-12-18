package com.md.agentplatform.server.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 文档多模态增强配置。
 *
 * <p>这里刻意把“视觉理解”和“向量化”分开：Embedding 模型负责生成向量，
 * 视觉模型负责 OCR/图片描述；两者是不同能力，不能因为配置了 embedding key
 * 就默认存在一个可用的视觉聊天模型。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "rag.multimodal")
public class RagMultimodalProperties {

    private boolean enabled = true;
    /** OpenAI 兼容视觉模型端点，例如 Ark 的 Chat Completions 地址。 */
    private String visionBaseUrl = "https://ark.cn-beijing.volces.com/api/v3";
    private String visionApiKey;
    /** Ark 支持图片和视频输入的视觉理解模型。 */
    private String visionModel = "doubao-seed-2-0-mini-260428";
    private int visionTimeoutMs = 120_000;
    private int visionMaxTokens = 2_048;

    /** 单个文档最多处理的资源数，防止超大文件把入库请求拖垮。 */
    private int maxResourcesPerDocument = 200;
    private int minImagePixels = 10_000;
    private int pageTextMinChars = 40;
    private float pageRenderDpi = 144f;
    /** 直接交给 Ark 视频理解时每秒采样的帧数。 */
    private double videoFps = 1.0;

    /** TOS 对象键前缀；与 Agent 生成文件分开，避免清理任务误删知识资源。 */
    private String tosPrefix = "md-agent-platform/rag-resources";
    /** 返回页面预览地址时的签名有效期。 */
    private long previewTtlSeconds = 3_600L;
}
