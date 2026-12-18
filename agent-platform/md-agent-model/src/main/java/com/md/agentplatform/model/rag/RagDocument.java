package com.md.agentplatform.model.rag;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 写入 Elasticsearch doc_vector 的统一文档 chunk。
 */
@Data
public class RagDocument {

    public static final String VISIBILITY_PUBLIC = "PUBLIC";
    public static final String VISIBILITY_PRIVATE = "PRIVATE";

    private String id;
    private Float[] contentDense;
    private String title;
    private String content;
    private String summary;
    private Map<String, Float> summarySparse;

    private String parentDocId;
    private Integer chunkIndex;
    private String channel;
    private String mediaType;
    private String sourceFileName;
    private String sourceUrl;
    private Integer pageNumber;
    private List<String> tags;

    private String docType;
    private String ownerUserId;
    private String ownerName;
    private String visibility;
    private String syncRunId;
    private Long ingestedAt;

    /** 来源侧可见性元数据；当前平台读取链路对所有已认证用户共享知识。 */
    private List<String> allowedUserKeys;
    private List<String> allowedGroupNames;
    /** 当前 chunk 内出现或关联的图片/视频资源，用于回答时回传 TOS 预览地址。 */
    private List<RagResource> resources;

    private String confluenceId;
    private String spaceKey;
    private String spaceId;
    private String spaceName;
    private String versionNumber;
    private String lastModified;
}
