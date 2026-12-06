package com.md.agentplatform.server.workspace;

import com.md.agentplatform.model.workspace.response.WorkspaceConfigCatalogRow;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigFileRow;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigVersionRow;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** TOS 工作区配置目录与版本元数据。对象正文不进入 MySQL。 */
@Mapper
public interface WorkspaceConfigMapper {

    @Insert("INSERT IGNORE INTO md_workspace_config_catalog"
            + " (agent_name, scope_type, scope_id, revision, updated_at_ms)"
            + " VALUES (#{agentName}, #{scopeType}, #{scopeId}, 0, #{now})")
    int ensureCatalog(@Param("agentName") String agentName,
                      @Param("scopeType") String scopeType,
                      @Param("scopeId") String scopeId,
                      @Param("now") long now);

    @Select("SELECT agent_name AS agentName, scope_type AS scopeType, scope_id AS scopeId,"
            + " revision, updated_at_ms AS updatedAtMs"
            + " FROM md_workspace_config_catalog"
            + " WHERE agent_name = #{agentName} AND scope_type = #{scopeType} AND scope_id = #{scopeId}"
            + " FOR UPDATE")
    WorkspaceConfigCatalogRow selectCatalogForUpdate(@Param("agentName") String agentName,
                                                     @Param("scopeType") String scopeType,
                                                     @Param("scopeId") String scopeId);

    @Update("UPDATE md_workspace_config_catalog SET revision = revision + 1, updated_at_ms = #{now}"
            + " WHERE agent_name = #{agentName} AND scope_type = #{scopeType} AND scope_id = #{scopeId}")
    int bumpRevision(@Param("agentName") String agentName,
                     @Param("scopeType") String scopeType,
                     @Param("scopeId") String scopeId,
                     @Param("now") long now);

    @Select("SELECT c.agent_name AS agentName, c.scope_type AS scopeType, c.scope_id AS scopeId,"
            + " c.revision, c.updated_at_ms AS updatedAtMs,"
            + " COUNT(CASE WHEN f.deleted = 0 THEN 1 END) AS fileCount,"
            + " COUNT(CASE WHEN f.deleted = 1 THEN 1 END) AS deletedCount"
            + " FROM md_workspace_config_catalog c"
            + " LEFT JOIN md_workspace_config_file f"
            + " ON f.agent_name = c.agent_name AND f.scope_type = c.scope_type AND f.scope_id = c.scope_id"
            + " GROUP BY c.agent_name, c.scope_type, c.scope_id, c.revision, c.updated_at_ms"
            + " ORDER BY c.agent_name, c.scope_type, c.scope_id")
    List<WorkspaceConfigCatalogRow> listCatalogs();

    @Select("SELECT agent_name AS agentName, scope_type AS scopeType, scope_id AS scopeId,"
            + " revision, updated_at_ms AS updatedAtMs"
            + " FROM md_workspace_config_catalog"
            + " WHERE agent_name = #{agentName} AND scope_type = #{scopeType} AND scope_id = #{scopeId}")
    WorkspaceConfigCatalogRow findCatalog(@Param("agentName") String agentName,
                                          @Param("scopeType") String scopeType,
                                          @Param("scopeId") String scopeId);

    @Select("SELECT agent_name AS agentName, scope_type AS scopeType, scope_id AS scopeId,"
            + " logical_path AS logicalPath, object_key AS objectKey, revision,"
            + " entity_version AS entityVersion, etag, sha256, size_bytes AS sizeBytes,"
            + " content_type AS contentType, deleted, created_by AS createdBy,"
            + " updated_by AS updatedBy, created_at_ms AS createdAtMs, updated_at_ms AS updatedAtMs"
            + " FROM md_workspace_config_file"
            + " WHERE agent_name = #{agentName} AND scope_type = #{scopeType} AND scope_id = #{scopeId}"
            + " ORDER BY logical_path")
    List<WorkspaceConfigFileRow> listFiles(@Param("agentName") String agentName,
                                           @Param("scopeType") String scopeType,
                                           @Param("scopeId") String scopeId);

    @Select("SELECT agent_name AS agentName, scope_type AS scopeType, scope_id AS scopeId,"
            + " logical_path AS logicalPath, object_key AS objectKey, revision,"
            + " entity_version AS entityVersion, etag, sha256, size_bytes AS sizeBytes,"
            + " content_type AS contentType, deleted, created_by AS createdBy,"
            + " updated_by AS updatedBy, created_at_ms AS createdAtMs, updated_at_ms AS updatedAtMs"
            + " FROM md_workspace_config_file"
            + " WHERE agent_name = #{agentName} AND scope_type = #{scopeType}"
            + " AND scope_id = #{scopeId} AND logical_path = #{logicalPath}")
    WorkspaceConfigFileRow findFile(@Param("agentName") String agentName,
                                    @Param("scopeType") String scopeType,
                                    @Param("scopeId") String scopeId,
                                    @Param("logicalPath") String logicalPath);

    @Insert("INSERT INTO md_workspace_config_file"
            + " (agent_name, scope_type, scope_id, logical_path, object_key, revision, entity_version,"
            + " etag, sha256, size_bytes, content_type, deleted, created_by, updated_by,"
            + " created_at_ms, updated_at_ms)"
            + " VALUES (#{row.agentName}, #{row.scopeType}, #{row.scopeId}, #{row.logicalPath},"
            + " #{row.objectKey}, #{row.revision}, 1, #{row.etag}, #{row.sha256}, #{row.sizeBytes},"
            + " #{row.contentType}, 0, #{actor}, #{actor}, #{now}, #{now})")
    int insertFile(@Param("row") WorkspaceConfigFileRow row,
                   @Param("actor") String actor,
                   @Param("now") long now);

    @Update("UPDATE md_workspace_config_file"
            + " SET object_key = #{row.objectKey}, revision = #{row.revision}, entity_version = entity_version + 1,"
            + " etag = #{row.etag}, sha256 = #{row.sha256}, size_bytes = #{row.sizeBytes},"
            + " content_type = #{row.contentType},"
            + " deleted = 0, updated_by = #{actor}, updated_at_ms = #{now}"
            + " WHERE agent_name = #{row.agentName} AND scope_type = #{row.scopeType}"
            + " AND scope_id = #{row.scopeId} AND logical_path = #{row.logicalPath}"
            + " AND entity_version = #{expectedVersion}")
    int updateFile(@Param("row") WorkspaceConfigFileRow row,
                   @Param("expectedVersion") long expectedVersion,
                   @Param("actor") String actor,
                   @Param("now") long now);

    @Update("UPDATE md_workspace_config_file"
            + " SET object_key = NULL, revision = #{revision}, entity_version = entity_version + 1,"
            + " etag = NULL, sha256 = NULL, size_bytes = 0, deleted = 1,"
            + " updated_by = #{actor}, updated_at_ms = #{now}"
            + " WHERE agent_name = #{agentName} AND scope_type = #{scopeType} AND scope_id = #{scopeId}"
            + " AND logical_path = #{logicalPath} AND deleted = 0")
    int tombstoneFile(@Param("agentName") String agentName,
                      @Param("scopeType") String scopeType,
                      @Param("scopeId") String scopeId,
                      @Param("logicalPath") String logicalPath,
                      @Param("revision") long revision,
                      @Param("actor") String actor,
                      @Param("now") long now);

    @Insert("INSERT INTO md_workspace_config_version"
            + " (version_id, agent_name, scope_type, scope_id, logical_path, revision, entity_version,"
            + " action, object_key, etag, sha256, size_bytes, change_note, created_by, created_at_ms)"
            + " VALUES (#{versionId}, #{agentName}, #{scopeType}, #{scopeId}, #{logicalPath}, #{revision},"
            + " #{entityVersion}, #{action}, #{objectKey}, #{etag}, #{sha256}, #{sizeBytes},"
            + " #{changeNote}, #{createdBy}, #{createdAtMs})")
    int insertVersion(WorkspaceConfigVersionRow row);

    @Select("SELECT version_id AS versionId, agent_name AS agentName, scope_type AS scopeType,"
            + " scope_id AS scopeId, logical_path AS logicalPath, revision, entity_version AS entityVersion,"
            + " action, object_key AS objectKey, etag, sha256, size_bytes AS sizeBytes,"
            + " change_note AS changeNote, created_by AS createdBy, created_at_ms AS createdAtMs"
            + " FROM md_workspace_config_version"
            + " WHERE agent_name = #{agentName} AND scope_type = #{scopeType} AND scope_id = #{scopeId}"
            + " AND logical_path = #{logicalPath}"
            + " ORDER BY revision DESC, created_at_ms DESC LIMIT #{limit}")
    List<WorkspaceConfigVersionRow> listVersions(@Param("agentName") String agentName,
                                                 @Param("scopeType") String scopeType,
                                                 @Param("scopeId") String scopeId,
                                                 @Param("logicalPath") String logicalPath,
                                                 @Param("limit") int limit);

    @Select("SELECT version_id AS versionId, agent_name AS agentName, scope_type AS scopeType,"
            + " scope_id AS scopeId, logical_path AS logicalPath, revision, entity_version AS entityVersion,"
            + " action, object_key AS objectKey, etag, sha256, size_bytes AS sizeBytes,"
            + " change_note AS changeNote, created_by AS createdBy, created_at_ms AS createdAtMs"
            + " FROM md_workspace_config_version"
            + " WHERE agent_name = #{agentName} AND scope_type = #{scopeType} AND scope_id = #{scopeId}"
            + " AND logical_path = #{logicalPath} AND version_id = #{versionId}")
    WorkspaceConfigVersionRow findVersion(@Param("agentName") String agentName,
                                          @Param("scopeType") String scopeType,
                                          @Param("scopeId") String scopeId,
                                          @Param("logicalPath") String logicalPath,
                                          @Param("versionId") String versionId);

    @Delete("DELETE FROM md_workspace_config_version WHERE agent_name = #{agentName}")
    int deleteVersionsForAgent(@Param("agentName") String agentName);
}
