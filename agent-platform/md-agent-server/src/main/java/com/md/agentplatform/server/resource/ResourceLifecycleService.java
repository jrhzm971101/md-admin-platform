package com.md.agentplatform.server.resource;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.server.controlplane.store.ResourceVersionInfo;

import java.util.List;

/** 资源生命周期公共流程：存在性、引用保护、发布、版本和回滚。 */
public interface ResourceLifecycleService {

    void delete(ResourceType type, String name, Runnable deleteAction);

    PublishResult publish(ResourceType type, String name, String operator, String changeNote);

    PublishResult rollback(ResourceType type, String name, int version, String operator);

    List<ResourceVersionInfo> versions(ResourceType type, String name);
}
