package com.example.chagok.parking_stream;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
public class ParkingStreamConfiguration {
    @Bean("parkingStreamExecutor")
    public ThreadPoolTaskExecutor parkingStreamExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(128);
        executor.setThreadNamePrefix("parking-sse-");
        return executor;
    }

    @Bean("parkingHeartbeatScheduler")
    public ThreadPoolTaskScheduler parkingHeartbeatScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("parking-heartbeat-");
        return scheduler;
    }
}
