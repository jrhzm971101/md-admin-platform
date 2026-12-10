package com.md.agentplatform.server.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.rag.response.RagAnswerResponse;
import com.md.agentplatform.server.rag.entity.RagAnswerRecordEntity;
import com.md.agentplatform.server.rag.mapper.RagAnswerRecordMapper;
import com.md.agentplatform.server.service.RagAnswerRecordService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 问答记录落库。
 *
 * <p>记录失败只打日志，不让一次数据库写入故障把已经生成的回答丢掉。
 */
@Service
public class RagAnswerRecordServiceImpl implements RagAnswerRecordService {

    private static final Logger log = LoggerFactory.getLogger(RagAnswerRecordServiceImpl.class);

    private final RagAnswerRecordMapper mapper;
    private final ObjectMapper objectMapper;
    private final DataSource dataSource;
    private final AtomicBoolean schemaReady = new AtomicBoolean(false);

    public RagAnswerRecordServiceImpl(
            RagAnswerRecordMapper mapper,
            ObjectMapper objectMapper,
            DataSource dataSource) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.dataSource = dataSource;
    }

    @Override
    public void record(String userId, RagAnswerResponse response) {
        if (response == null) {
            return;
        }
        try {
            ensureSchema();
            RagAnswerRecordEntity entity = new RagAnswerRecordEntity();
            entity.setQueryId(response.queryId());
            entity.setUserId(userId);
            entity.setMode(response.mode());
            entity.setPromptVersion(response.promptVersion());
            entity.setQueryText(response.query());
            entity.setAnswer(response.answer());
            entity.setModelRef(response.modelRef());
            entity.setModelName(response.modelName());
            entity.setProvider(response.provider());
            entity.setAgentId(response.agentId());
            entity.setSessionId(response.sessionId());
            entity.setRunId(response.runId());
            entity.setSourcesJson(objectMapper.writeValueAsString(response.sources()));
            entity.setSourceCount(response.sources() == null ? 0 : response.sources().size());
            entity.setRetrievalElapsedMs(response.retrievalElapsedMs());
            entity.setGenerationElapsedMs(response.generationElapsedMs());
            entity.setElapsedMs(response.elapsedMs());
            entity.setInputTokens(response.inputTokens());
            entity.setOutputTokens(response.outputTokens());
            entity.setCreatedAtMs(System.currentTimeMillis());
            mapper.insert(entity);
        } catch (JsonProcessingException e) {
            log.error("[RAG] 问答引用序列化失败 queryId={}", response.queryId(), e);
        } catch (Exception e) {
            log.error("[RAG] 问答记录落库失败 queryId={}", response.queryId(), e);
        }
    }

    /**
     * RAG schema 使用幂等 DDL；首次写评测样本前执行一次，兼容已有部署。
     */
    private void ensureSchema() {
        if (schemaReady.get()) {
            return;
        }
        synchronized (schemaReady) {
            if (schemaReady.get()) {
                return;
            }
            ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                    new ClassPathResource("db/rag-schema.sql"));
            populator.execute(dataSource);
            schemaReady.set(true);
        }
    }
}
