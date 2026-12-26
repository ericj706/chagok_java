package com.example.chagok.coupon;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

class RedisCouponWalletCacheTest {
    @Test void unavailableCacheFallsBackWithoutFailingCommittedBusinessAction() {
        var redis=mock(StringRedisTemplate.class,RETURNS_DEEP_STUBS);
        when(redis.opsForValue().get(anyString())).thenThrow(new RedisConnectionFailureException("unavailable"));
        doThrow(new RedisConnectionFailureException("unavailable")).when(redis).execute(any(org.springframework.data.redis.core.SessionCallback.class));
        var cache=new RedisCouponWalletCache(redis,JsonMapper.builder().build(),5,"cache-test");
        assertNull(cache.read(1).value()); assertNull(cache.read(1).version());
        assertDoesNotThrow(()->cache.put(1,"0",List.of()));
        assertDoesNotThrow(()->cache.invalidate(1));
    }
    @Test @EnabledIfEnvironmentVariable(named="COUPON_TEST_REDIS_PORT",matches="[0-9]+")
    void invalidationFencesLateCachePopulationAndDataHasTtl() {
        var factory=new LettuceConnectionFactory("localhost",Integer.parseInt(System.getenv("COUPON_TEST_REDIS_PORT")));
        factory.afterPropertiesSet(); var redis=new StringRedisTemplate(factory);
        var cache=new RedisCouponWalletCache(redis,JsonMapper.builder().build(),5,"cache-test-"+UUID.randomUUID());
        try {
            String old=cache.read(1).version(); cache.invalidate(1);
            cache.put(1,old,List.of()); assertNull(cache.read(1).value(),"an old DB read must not overwrite invalidation");
            var value=new CouponService.CouponView(1L,"free","code","ISSUED",Instant.now(),Instant.now().plusSeconds(86400),null);
            cache.put(1,cache.read(1).version(),List.of(value));
            assertEquals(value,cache.read(1).value().getFirst());
            long ttl=redis.getExpire(cache.dataKey(1),TimeUnit.MILLISECONDS); assertTrue(ttl>0 && ttl<=5000);
            cache.invalidate(1); assertNull(cache.read(1).value());
        } finally { redis.delete(List.of(cache.dataKey(1),cache.versionKey(1))); factory.destroy(); }
    }
}
