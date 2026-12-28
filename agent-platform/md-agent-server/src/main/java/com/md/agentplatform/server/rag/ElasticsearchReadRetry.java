package com.md.agentplatform.server.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

/**
 * Elasticsearch 只读请求的轻量重试。
 *
 * <p>RAG 后端与 Elasticsearch 之间经过公网 NLB，空闲长连接可能在中间设备被回收。
 * 首次复用旧连接时会收到 {@code Connection reset}，随后新建连接即可成功。
 * 对文档列表、统计和检索这类幂等读请求重试一次，避免页面首次加载直接报 503。
 */
public final class ElasticsearchReadRetry {

    private static final Logger log =
            LoggerFactory.getLogger(ElasticsearchReadRetry.class);
    private static final long RETRY_BACKOFF_MS = 120L;

    private ElasticsearchReadRetry() {
    }

    public static <T> T execute(String operation, ReadCall<T> call) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                return call.execute();
            } catch (IOException error) {
                if (attempt >= 2) {
                    throw error;
                }
                log.warn("[RAG] Elasticsearch {} 读取连接异常，重试一次: {}",
                        operation, error.getMessage());
                try {
                    Thread.sleep(RETRY_BACKOFF_MS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw error;
                }
            }
        }
    }

    @FunctionalInterface
    public interface ReadCall<T> {
        T execute() throws IOException;
    }
}
