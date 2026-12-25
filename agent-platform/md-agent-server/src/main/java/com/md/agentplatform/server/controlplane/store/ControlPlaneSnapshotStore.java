package com.md.agentplatform.server.controlplane.store;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.resource.entity.ResourceVersionEntity;
import com.md.agentplatform.server.controlplane.store.mapper.ResourceVersionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 受治理资源版本快照的独立序列化与持久化。 */
final class ControlPlaneSnapshotStore {

    private static final Logger log = LoggerFactory.getLogger(ControlPlaneSnapshotStore.class);

    private final ResourceVersionMapper versionMapper;
    private final ObjectMapper snapshotMapper = new ObjectMapper();

    ControlPlaneSnapshotStore(ResourceVersionMapper versionMapper) {
        this.versionMapper = versionMapper;
    }

    void write(
            ResourceType type,
            String name,
            Integer version,
            Object payload,
            String changeNote,
            String operator,
            long now) {
        int snapshotVersion = version == null ? 1 : version;
        versionMapper.delete(Wrappers.<ResourceVersionEntity>lambdaQuery()
                .eq(ResourceVersionEntity::getResourceType, type.name())
                .eq(ResourceVersionEntity::getResourceName, name)
                .eq(ResourceVersionEntity::getVersion, snapshotVersion));
        ResourceVersionEntity snapshot = new ResourceVersionEntity();
        snapshot.setResourceType(type.name());
        snapshot.setResourceName(name);
        snapshot.setVersion(snapshotVersion);
        snapshot.setSnapshotJson(toJson(payload));
        snapshot.setChangeNote(changeNote);
        snapshot.setCreatedAtMs(now);
        snapshot.setCreatedBy(operator);
        versionMapper.insert(snapshot);
        log.info("控制面发布 {}: {} v{} operator={} 变更说明={}",
                type, name, snapshotVersion, operator, changeNote);
    }

    ResourceVersionEntity find(ResourceType type, String name, int version) {
        return versionMapper.selectOne(Wrappers.<ResourceVersionEntity>lambdaQuery()
                .eq(ResourceVersionEntity::getResourceType, type.name())
                .eq(ResourceVersionEntity::getResourceName, name)
                .eq(ResourceVersionEntity::getVersion, version));
    }

    private String toJson(Object payload) {
        try {
            return snapshotMapper.writeValueAsString(payload);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException(
                    "快照序列化失败: " + payload.getClass().getSimpleName(), error);
        }
    }

    <T> T read(ResourceVersionEntity snapshot, Class<T> payloadType) {
        try {
            return snapshotMapper.readValue(snapshot.getSnapshotJson(), payloadType);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("快照反序列化失败: " + snapshot.getResourceType() + " "
                    + snapshot.getResourceName() + " v" + snapshot.getVersion(), error);
        }
    }
}
