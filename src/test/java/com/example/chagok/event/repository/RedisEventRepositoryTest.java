package com.example.chagok.event.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;
import com.example.chagok.event.model.*;

/** Optional real Redis tests. A unique prefix prevents touching application keys. */
@EnabledIfEnvironmentVariable(named="COUPON_TEST_REDIS_PORT",matches="[0-9]+")
class RedisEventRepositoryTest extends EventRepositoryConcurrencyTest {
    LettuceConnectionFactory connection;
    StringRedisTemplate redis;
    final String prefix="coupon-test-"+UUID.randomUUID();
    @Override protected EventRepository create() {
        connection=new LettuceConnectionFactory("localhost",Integer.parseInt(System.getenv("COUPON_TEST_REDIS_PORT")));
        connection.afterPropertiesSet(); redis=new StringRedisTemplate(connection);
        return new RedisEventRepository(redis,JsonMapper.builder().build(),coupons,properties,clock,prefix);
    }
    @AfterEach void cleanup() {
        if(redis!=null) { var keys=redis.keys(prefix+":*"); if(keys!=null && !keys.isEmpty()) redis.delete(keys); }
        if(connection!=null) connection.destroy();
    }
    private RedisEventRepository restart() {
        return new RedisEventRepository(redis,JsonMapper.builder().build(),coupons,properties,clock,prefix);
    }
    @Test void restartRequeuesUncommittedReservationsInTheirOriginalOrder() {
        String id=repository.start("free",3).eventId();
        repository.join(1); repository.join(2); repository.join(3);
        repository.reserveNext(); repository.reserveNext();
        when(coupons.issuedCode(eq(id),anyLong())).thenReturn(Optional.empty());
        when(coupons.issuedQuantity(id)).thenReturn(0);
        var recovered=restart(); recovered.recoverReservations();
        for(int i=1;i<=3;i++) assertEquals(i,recovered.reserveNext().orElseThrow().ticketNumber());
    }
    @Test void restartRecognizesDatabaseCommitBeforeRedisStatusWasSaved() {
        String id=repository.start("free",1).eventId(); repository.join(1); repository.join(2); repository.reserveNext();
        when(coupons.issuedCode(id,1)).thenReturn(Optional.of("already-committed"));
        when(coupons.issuedQuantity(id)).thenReturn(1);
        var recovered=restart(); recovered.recoverReservations();
        assertEquals(QueueStatus.ISSUED,recovered.getStatus(1).status());
        assertEquals("already-committed",recovered.getStatus(1).couponCode());
        assertEquals(QueueStatus.SOLD_OUT,recovered.getStatus(2).status());
        assertEquals(1,recovered.getEvent().issuedQuantity()); assertTrue(recovered.reserveNext().isEmpty());
        verify(coupons,never()).issue(anyString(),anyLong(),any());
    }
}
