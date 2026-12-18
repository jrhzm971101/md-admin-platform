package com.md.agentplatform.server.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * RAG 文档解析与切片参数。前缀 {@code rag}。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "rag")
public class RagProperties {

    private int chunkSize = 1200;
    private int chunkOverlap = 200;
    private int summaryChars = 800;
    private long maxFileBytes = 100L * 1024 * 1024;
    private int connectTimeoutMs = 10_000;
    private int readTimeoutMs = 60_000;
    private int maxChunksPerDocument = 5000;
    /** 无 TOS 的本地环境保存异步上传暂存文件的位置。 */
    private String ingestionStagingDir =
            java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "md-rag-ingestion")
                    .toString();
}
