package com.md.agentplatform.server.rag;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.md.agentplatform.model.rag.RagDocument;
import com.md.agentplatform.server.config.RrfProperties;
import org.springframework.stereotype.Component;

/**
 * RAG 文档权限条件。页面 API 与 Agent 工具共用同一口径。
 */
@Component
public class RagAccessControl {

    private final RrfProperties rrfProperties;

    public RagAccessControl(RrfProperties rrfProperties) {
        this.rrfProperties = rrfProperties;
    }

    public Query visibilityFilter(String userId, boolean includeAll) {
        if (includeAll) {
            return Query.of(q -> q.matchAll(m -> m));
        }
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("缺少可信用户身份，不能访问知识库");
        }
        return Query.of(q -> q.bool(bool -> {
            bool.should(s -> s.term(t -> t
                    .field("visibility")
                    .value(RagDocument.VISIBILITY_PUBLIC)));
            bool.should(s -> s.term(t -> t
                    .field("allowedUserKeys")
                    .value(userId)));
            if (rrfProperties.isLegacyDocumentsPublic()) {
                bool.should(s -> s.bool(legacy -> legacy
                        .mustNot(m -> m.exists(e -> e.field("visibility")))
                        .mustNot(m -> m.exists(e -> e.field("allowedUserKeys")))));
            }
            return bool.minimumShouldMatch("1");
        }));
    }
}
