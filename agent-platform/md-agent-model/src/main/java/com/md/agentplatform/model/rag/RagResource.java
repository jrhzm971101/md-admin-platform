package com.md.agentplatform.model.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 文档中的一份图片/视频资源。
 *
 * <p>ES 只保存不可变的 TOS 定位信息，不保存会过期的预签名 URL。页面展示时由
 * {@code RagResourceService} 根据存储键即时换取短期预览地址。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagResource {

    private String resourceId;
    /** IMAGE / VIDEO。 */
    private String modality;
    private String mimeType;
    private String fileName;

    /** 稳定地址：tos://bucket/key，便于审计和重建，不直接交给浏览器。 */
    private String storageUri;
    private String storageKey;
    /** 图片缩略图或视频首帧的稳定地址。 */
    private String thumbnailUri;
    private String thumbnailKey;

    /** 图片在 PDF/Word 中的真实页码；视频为空。 */
    private Integer pageNumber;
    /** 视频片段起止时间，单位毫秒。 */
    private Long timeStartMs;
    private Long timeEndMs;

    /** 视觉模型生成的描述和 OCR 文本；它们同时会写入 chunk.content。 */
    private String caption;
    private String ocrText;
}
