package com.md.agentplatform.server.controlplane.store;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.resource.entity.ModelEntity;
import com.md.agentplatform.model.resource.entity.ResourceVersionEntity;
import com.md.agentplatform.server.controlplane.store.mapper.ModelMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ResourceVersionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/** 模型目录的草稿读写与默认模型唯一性维护。 */
final class ModelControlPlaneStore {

    private static final Logger log = LoggerFactory.getLogger(ModelControlPlaneStore.class);

    private final ModelMapper modelMapper;
    private final ResourceVersionMapper versionMapper;

    ModelControlPlaneStore(ModelMapper modelMapper, ResourceVersionMapper versionMapper) {
        this.modelMapper = modelMapper;
        this.versionMapper = versionMapper;
    }

    List<ModelEntity> list() {
        return modelMapper.selectList(Wrappers.<ModelEntity>lambdaQuery()
                .orderByAsc(ModelEntity::getDisplayName)
                .orderByAsc(ModelEntity::getModelKey));
    }

    ModelEntity find(String modelKey) {
        return isBlank(modelKey) ? null : modelMapper.selectById(modelKey);
    }

    boolean create(ModelEntity model, String operator) {
        String key = model.getModelKey();
        if (modelMapper.selectById(key) != null) return false;
        if (Boolean.TRUE.equals(model.getIsDefault())) clearDefault(key);
        model.initGovernance(operator, System.currentTimeMillis());
        modelMapper.insert(model);
        log.info("控制面新建 模型: {} operator={}", key, operator);
        return true;
    }

    boolean save(ModelEntity model, String operator) {
        String key = model.getModelKey();
        ModelEntity existing = modelMapper.selectById(key);
        if (existing == null) return false;
        if (Boolean.TRUE.equals(model.getIsDefault())) clearDefault(key);
        model.advanceDraft(existing, operator, System.currentTimeMillis());
        modelMapper.deleteById(key);
        modelMapper.insert(model);
        log.info("控制面保存 模型 草稿: {} → v{} status={} operator={}",
                key, model.getVersion(), model.getStatus(), operator);
        return true;
    }

    void delete(String modelKey) {
        if (isBlank(modelKey)) return;
        modelMapper.deleteById(modelKey);
        int snapshots = versionMapper.delete(Wrappers.<ResourceVersionEntity>lambdaQuery()
                .eq(ResourceVersionEntity::getResourceType, ResourceType.MODEL.name())
                .eq(ResourceVersionEntity::getResourceName, modelKey));
        log.info("控制面删除模型: {}（含 {} 份版本快照）", modelKey, snapshots);
    }

    private void clearDefault(String keepKey) {
        List<ModelEntity> defaults = modelMapper.selectList(Wrappers.<ModelEntity>lambdaQuery()
                .eq(ModelEntity::getIsDefault, true));
        for (ModelEntity row : defaults) {
            if (row.getModelKey().equals(keepKey)) continue;
            row.setIsDefault(false);
            modelMapper.updateById(row);
            log.info("控制面取消旧的默认模型标记: {}", row.getModelKey());
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
