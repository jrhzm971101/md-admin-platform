package com.md.agentplatform.server.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.server.rag.entity.RagAnswerRecordEntity;

/** RAG 问答评测样本只追加，不在线更新。 */
public interface RagAnswerRecordMapper extends BaseMapper<RagAnswerRecordEntity> {
}
