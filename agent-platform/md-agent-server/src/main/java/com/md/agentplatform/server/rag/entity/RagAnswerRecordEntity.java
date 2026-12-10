package com.md.agentplatform.server.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 一次知识问答的不可变评测样本。
 *
 * <p>保存当次实际使用的模型或 Agent、完整问题、答案、引用和耗时。
 * 之后即使模型配置或知识库内容发生变化，也能按当时的输入输出复盘。
 */
@Getter
@Setter
@TableName("md_rag_answer_record")
public class RagAnswerRecordEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private String queryId;
    private String userId;
    private String mode;
    private String promptVersion;
    private String queryText;
    private String answer;
    private String modelRef;
    private String modelName;
    private String provider;
    private String agentId;
    private String sessionId;
    private String runId;
    private String sourcesJson;
    private int sourceCount;
    private long retrievalElapsedMs;
    private long generationElapsedMs;
    private long elapsedMs;
    private int inputTokens;
    private int outputTokens;
    private long createdAtMs;
}
