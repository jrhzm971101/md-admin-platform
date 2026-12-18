package com.md.agentplatform.server.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 会话标题 LLM 使用独立有界线程池，避免占用主 Agent 执行线程。 */
@Configuration
public class ChatSessionTitleConfig {

    private static final Logger log = LoggerFactory.getLogger(ChatSessionTitleConfig.class);

    @Bean("chatTitleExecutor")
    public ThreadPoolTaskExecutor chatTitleExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("chat-title-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(5);
        executor.setRejectedExecutionHandler((task, pool) -> {
            log.warn("[SessionTitle] executor saturated: active={} queue={}",
                    pool.getActiveCount(), pool.getQueue().size());
            throw new java.util.concurrent.RejectedExecutionException("chatTitleExecutor saturated");
        });
        executor.initialize();
        return executor;
    }
}
