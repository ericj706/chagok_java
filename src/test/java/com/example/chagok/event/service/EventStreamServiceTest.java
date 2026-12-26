package com.example.chagok.event.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import org.springframework.data.redis.RedisConnectionFailureException;
import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.repository.EventRepository;

class EventStreamServiceTest {
    @Test void failedRedisLookupDoesNotConsumeMemberConnectionLimit() {
        var repository=mock(EventRepository.class);
        when(repository.getStatus(1L)).thenThrow(new RedisConnectionFailureException("unavailable"));
        var properties=new EventProperties("free",3,100,3,0,30000,1000,1);
        var streams=new EventStreamService(repository,properties,mock(TaskExecutor.class),Clock.systemUTC());
        // With maxConnections=1, a leaked first connection would make the second attempt return 429.
        assertThrows(RedisConnectionFailureException.class,()->streams.subscribe(1));
        assertThrows(RedisConnectionFailureException.class,()->streams.subscribe(1));
        verify(repository,times(2)).getStatus(1L);
    }
}
