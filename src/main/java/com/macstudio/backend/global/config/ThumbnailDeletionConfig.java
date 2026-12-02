package com.macstudio.backend.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
public class ThumbnailDeletionConfig {
    /** Slow S3 calls must not hold a database connection or occupy a servlet worker after commit. */
    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor thumbnailDeletionExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("thumbnail-delete-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(64);
        return executor;
    }
}
