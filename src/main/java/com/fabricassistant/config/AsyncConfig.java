package com.fabricassistant.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Configuration
public class AsyncConfig {

    /** Runs ingestion jobs; one at a time per instance keeps model rate limits predictable. */
    @Bean(name = "ingestionExecutor")
    public Executor ingestionExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("ingest-");
        executor.initialize();
        return executor;
    }

    /** Used by AiCallGuard to enforce timeouts on blocking model calls. */
    @Bean(name = "aiCallExecutor", destroyMethod = "shutdown")
    public ExecutorService aiCallExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
