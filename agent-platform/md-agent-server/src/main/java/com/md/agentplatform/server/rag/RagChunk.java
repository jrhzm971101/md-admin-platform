package com.md.agentplatform.server.rag;

import com.md.agentplatform.model.rag.RagResource;

import java.util.List;

/**
 * 入库前的可检索切片。
 *
 * <p>content 是给 BM25/Embedding/生成模型看的文本；resources 是给页面展示用的
 * 结构化资源引用。OCR 和视觉描述已经写入 content，因此不会因为资源不是文字而漏召回。
 */
public record RagChunk(String content, List<RagResource> resources) {

    public RagChunk {
        resources = resources == null ? List.of() : List.copyOf(resources);
    }

    public static RagChunk text(String content) {
        return new RagChunk(content, List.of());
    }
}
