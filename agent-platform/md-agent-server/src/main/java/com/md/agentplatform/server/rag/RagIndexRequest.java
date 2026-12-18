package com.md.agentplatform.server.rag;

import lombok.Builder;

import java.util.List;

/**
 * 一次父文档索引请求。上传文档和 Wiki 页面都走同一条写入链。
 */
@Builder
public record RagIndexRequest(
        String parentDocId,
        String titleBase,
        String sourceName,
        String sourceUrl,
        String channel,
        String docType,
        String mediaType,
        String ownerUserId,
        String ownerName,
        String visibility,
        List<String> allowedUserKeys,
        List<String> allowedGroupNames,
        String syncRunId,
        List<RagChunk> chunks,
        String confluenceId,
        String spaceKey,
        String spaceId,
        String spaceName,
        String versionNumber,
        String lastModified) {
}
