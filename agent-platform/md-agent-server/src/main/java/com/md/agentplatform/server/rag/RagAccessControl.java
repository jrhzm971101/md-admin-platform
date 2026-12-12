package com.md.agentplatform.server.rag;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * RAG 知识库的读写边界。
 *
 * <p>知识内容对所有已认证用户共享；维护权限仍绑定文档所有者。
 */
@Component
public class RagAccessControl {

    /** 页面、检索和 Agent 工具统一使用全量读取条件。 */
    public Query readFilter() {
        return Query.of(q -> q.matchAll(m -> m));
    }

    /** 删除等变更仍按所有者隔离；管理员可以维护全部文档。 */
    public void assertCanModify(String ownerUserId, String userId, boolean includeAll) {
        if (userId == null || userId.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "缺少可信用户身份，不能维护知识库");
        }
        if (!includeAll && !userId.equals(ownerUserId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "只能修改自己上传的知识库文档");
        }
    }
}
