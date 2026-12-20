package com.inloe.poc.video;

import java.util.concurrent.Executor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 视频解析线程池：与请求线程隔离，队列过载时由提交方拒绝（enqueue 捕获并记为失败）。 */
@Configuration
public class VideoConfig {

    @Bean(name = "videoExecutor")
    public Executor videoExecutor(VideoProperties props) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        int threads = Math.max(1, props.workerThreads());
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("video-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }
}
