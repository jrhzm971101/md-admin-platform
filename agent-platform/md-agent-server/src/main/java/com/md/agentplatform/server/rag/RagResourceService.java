package com.md.agentplatform.server.rag;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import com.md.agentplatform.model.rag.RagResource;
import com.md.agentplatform.model.rag.response.RagResourceView;
import com.md.agentplatform.model.rsp.ElasticDocRsp;
import com.md.agentplatform.server.config.RagMultimodalProperties;
import com.md.agentplatform.server.config.RrfProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 ES 中稳定的 TOS 定位转换为页面可访问的短期地址。
 *
 * <p>签名只发生在读取响应阶段；ES 和文档正文从不保存短期 URL。这样重建索引、
 * 调整域名或修改签名策略都不会产生需要批量清洗的过期链接。
 */
@Service
public class RagResourceService {

    private final ObjectProvider<RagResourceStorage> storageProvider;
    private final RagMultimodalProperties properties;
    private final ElasticsearchClient esClient;
    private final RrfProperties rrfProperties;

    public RagResourceService(
            ObjectProvider<RagResourceStorage> storageProvider,
            RagMultimodalProperties properties,
            ElasticsearchClient esClient,
            RrfProperties rrfProperties) {
        this.storageProvider = storageProvider;
        this.properties = properties;
        this.esClient = esClient;
        this.rrfProperties = rrfProperties;
    }

    public List<RagResourceView> views(List<RagResource> resources) {
        if (resources == null || resources.isEmpty()) {
            return List.of();
        }
        RagResourceStorage storage = storageProvider.getIfAvailable();
        long ttl = Math.max(60, properties.getPreviewTtlSeconds());
        long expiresAt = System.currentTimeMillis() + ttl * 1_000L;
        List<RagResourceView> result = new ArrayList<>();
        for (RagResource resource : resources) {
            if (resource == null || resource.getResourceId() == null) {
                continue;
            }
            String preview = null;
            String thumbnail = null;
            String status = "READY";
            if (storage == null) {
                status = "UNAVAILABLE";
            } else {
                try {
                    preview = storage.presignedUrl(resource.getStorageKey(), ttl);
                    thumbnail = resource.getThumbnailKey() == null
                            || resource.getThumbnailKey().equals(resource.getStorageKey())
                            ? preview
                            : storage.presignedUrl(resource.getThumbnailKey(), ttl);
                } catch (RuntimeException e) {
                    status = "UNAVAILABLE";
                }
            }
            result.add(new RagResourceView(
                    resource.getResourceId(),
                    resource.getModality(),
                    resource.getMimeType(),
                    resource.getFileName(),
                    preview,
                    thumbnail,
                    resource.getPageNumber(),
                    resource.getTimeStartMs(),
                    resource.getTimeEndMs(),
                    resource.getCaption(),
                    resource.getOcrText(),
                    status,
                    status.equals("READY") ? expiresAt : null));
        }
        return List.copyOf(result);
    }

    /**
     * 旧会话重新打开时，localStorage 中的签名地址通常已经过期。
     * 页面用稳定 resourceId 调这里换取一份新签名，不把 TOS key 暴露给浏览器。
     */
    public RagResourceView resolve(String resourceId) {
        if (resourceId == null || resourceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "resourceId 不能为空");
        }
        try {
            SearchResponse<ElasticDocRsp> response = ElasticsearchReadRetry.execute(
                    "resources.resolve", () -> esClient.search(s -> s
                    .index(rrfProperties.getIndexName())
                    .query(q -> q.nested(n -> n
                            .path("resources")
                            .query(inner -> inner.term(term -> term
                                    .field("resources.resourceId")
                                    .value(resourceId)))))
                    .size(1),
                    ElasticDocRsp.class));
            for (var hit : response.hits().hits()) {
                if (hit.source() == null || hit.source().getResources() == null) {
                    continue;
                }
                for (RagResource resource : hit.source().getResources()) {
                    if (resourceId.equals(resource.getResourceId())) {
                        List<RagResourceView> views = views(List.of(resource));
                        if (!views.isEmpty()) {
                            return views.getFirst();
                        }
                    }
                }
            }
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "知识库资源不存在");
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "知识库资源暂时不可用", e);
        }
    }
}
