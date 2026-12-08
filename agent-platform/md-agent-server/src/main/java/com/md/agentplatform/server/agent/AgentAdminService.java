package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.model.agent.response.AgentOptionView;
import com.md.agentplatform.model.agent.response.AgentRowView;
import com.md.agentplatform.model.common.response.PageResult;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.util.List;

/** Agent 管理用例接口：Controller 只依赖本接口，不依赖 Store 或运行时组件。 */
public interface AgentAdminService {

    Mono<List<AgentRowView>> list(Jwt jwt);

    Mono<List<AgentOptionView>> listOptions(Jwt jwt);

    Mono<PageResult<AgentRowView>> listPage(
            Jwt jwt, String keyword, String agentType, String status,
            String category, int page, int size);

    Mono<List<ToolMeta>> availableTools(Jwt jwt);

    Mono<AgentDefinitionBundle> detail(String name);

    Mono<List<ResourceVersionInfo>> versions(String name);

    Mono<AgentDefinitionBundle> create(AgentDefinitionBundle body, String operator);

    Mono<AgentDefinitionBundle> save(String name, AgentDefinitionBundle body, String operator);

    Mono<Void> delete(String name);

    Mono<PublishResult> publish(String name, String operator, String changeNote);

    Mono<PublishResult> rollback(String name, int version, String operator);

    Mono<String> reload(String name);

    Mono<Integer> reloadAll();
}
