package com.weave.file.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 转正线程池
 */
@Configuration
public class PromoteExecutorConfig {

    public static final String PROMOTE_EXECUTOR = "promoteExecutor";

    @Bean(name = PROMOTE_EXECUTOR)
    public ThreadPoolTaskExecutor promoteExecutor(PromoteProperties properties) {
        int poolSize = Math.max(1, properties.getPoolSize());
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        executor.setThreadNamePrefix("file-promote-");
        executor.setDaemon(true);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(Math.max(0, (int) properties.getAwaitTermination().toSeconds()));
        return executor;
    }
}
