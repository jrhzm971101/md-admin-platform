package com.md.agentplatform.server.workspace;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 运行态文件页的会话候选查询。 */
@Mapper
public interface WorkspaceRuntimeMapper {

    /**
     * 一个用户在某个 agent 下真正发起过的顶层会话。
     *
     * <p>过滤 {@code parent_run_id}：子 Agent 也会产生 run，但它的 session 不是工作区记忆
     * 浏览入口。子会话若需要排查，应从父会话的执行链路进入，而不是让下拉框混入一批临时 id。
     */
    @Select("SELECT r.session_id AS sessionId,"
            + " r.user_id AS userId,"
            + " COUNT(*) AS runs,"
            + " MAX(r.started_at_ms) AS lastActiveMs"
            + " FROM md_agent_run r"
            + " WHERE r.agent_name = #{agentName}"
            + " AND r.user_id = #{userId}"
            + " AND r.session_id IS NOT NULL"
            + " AND r.session_id <> ''"
            + " AND r.parent_run_id IS NULL"
            + " GROUP BY r.session_id, r.user_id"
            + " ORDER BY lastActiveMs DESC"
            + " LIMIT 200")
    List<WorkspaceRuntimeSessionRow> listSessions(
            @Param("agentName") String agentName,
            @Param("userId") String userId);
}
