package com.md.admin.gateway.config;

import com.md.admin.gateway.config.MdGatewayProperties.RouteSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.handler.predicate.PredicateDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * 把配置里的 md.gateway.routes 翻译成 Gateway 的 RouteDefinition。
 *
 * <p>为什么要有这一层：Gateway 4.3.0 的原生 {@code spring.cloud.gateway.server.webflux.routes}
 * 在当前依赖组合下绑不上（predicates 和 uri 同时出现时 uri 静默丢失，网关启动时
 * 报 "routes[0].uri Value: null"，详见 application.yml 的注释）。翻译本身没有任何
 * 业务判断，就是"读配置、构造对象"，所以不加中间抽象。
 *
 * <p>交给 Gateway 的是 RouteDefinitionLocator：路由匹配、断言生效、过滤器链这些仍然
 * 全部走 Gateway 自己的实现，这里只负责提供数据。
 */
@Configuration
public class GatewayRoutesConfig {

    private static final Logger log = LoggerFactory.getLogger(GatewayRoutesConfig.class);

    @Bean
    public RouteDefinitionLocator mdRoutesFromConfig(MdGatewayProperties properties) {
        List<RouteDefinition> definitions = new ArrayList<>();
        for (RouteSpec spec : properties.getRoutes()) {
            definitions.add(toDefinition(spec));
        }
        log.info("[md-gateway] 已从配置加载 {} 条路由: {}", definitions.size(), describe(definitions));
        return () -> Flux.fromIterable(definitions);
    }

    private RouteDefinition toDefinition(RouteSpec spec) {
        // 配错的三种形态都在启动时直接失败，不要留到运行期：一条没有断言的路由会匹配
        // 所有请求（等于把网关变成开放代理），而 uri 为空只会在转发那一刻才炸，
        // 那时候日志里已经看不出是哪条路由配错了。
        if (isBlank(spec.id())) {
            throw new IllegalStateException("md.gateway.routes 里有路由没写 id，无法定位是哪一条");
        }
        if (isBlank(spec.uri())) {
            throw new IllegalStateException("路由 " + spec.id() + " 没写 uri");
        }
        if (spec.predicates() == null || spec.predicates().isEmpty()) {
            throw new IllegalStateException("路由 " + spec.id() + " 没写 predicates："
                    + "没有断言的路由会匹配所有请求，已拒绝启动");
        }
        RouteDefinition definition = new RouteDefinition();
        definition.setId(spec.id());
        definition.setUri(URI.create(spec.uri()));
        definition.setPredicates(toPredicates(spec));
        return definition;
    }

    /**
     * 断言字符串直接用 Gateway 的 PredicateDefinition 解析（{@code Path=/a/**,/b/**}），
     * 这样配置写法与 Gateway 文档一致；将来上游绑定修好，把 YAML 挪回原生前缀即可。
     */
    private List<PredicateDefinition> toPredicates(RouteSpec spec) {
        List<PredicateDefinition> predicates = new ArrayList<>();
        for (String text : spec.predicates()) {
            predicates.add(new PredicateDefinition(text));
        }
        return predicates;
    }

    private boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    /** 启动日志里把路由摊平打出来：路由配错时第一眼就能看见，不用去猜哪条没生效。 */
    private String describe(List<RouteDefinition> definitions) {
        StringBuilder text = new StringBuilder();
        for (RouteDefinition definition : definitions) {
            if (!text.isEmpty()) {
                text.append(" | ");
            }
            text.append(definition.getId()).append(" -> ").append(definition.getUri());
            for (PredicateDefinition predicate : definition.getPredicates()) {
                text.append(' ').append(predicate.getName()).append(predicate.getArgs().values());
            }
        }
        return text.toString();
    }
}
