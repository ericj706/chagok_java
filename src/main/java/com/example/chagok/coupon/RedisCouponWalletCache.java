package com.example.chagok.coupon;

import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Read-only optimization. PostgreSQL always decides ownership, expiry and redemption. */
@Component @ConditionalOnProperty(name="app.coupon.wallet-cache.enabled",havingValue="true")
public class RedisCouponWalletCache implements CouponWalletCache {
    private static final Logger log=LoggerFactory.getLogger(RedisCouponWalletCache.class);
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final Duration ttl;
    private final String prefix;
    public RedisCouponWalletCache(StringRedisTemplate redis,ObjectMapper mapper,
            @Value("${app.coupon.wallet-cache.ttl-seconds:5}") int seconds,
            @Value("${app.event.redis-prefix:chagok}") String prefix) {
        if(seconds<1 || seconds>60) throw new IllegalArgumentException("wallet cache TTL must be 1..60 seconds");
        if(prefix.isBlank() || prefix.contains("{") || prefix.contains("}")) throw new IllegalArgumentException("Invalid Redis prefix");
        this.redis=redis; this.mapper=mapper; this.ttl=Duration.ofSeconds(seconds);
        this.prefix=prefix;
    }
    public String dataKey(long id) { return prefix+":{coupon-wallet:"+id+"}:data"; }
    public String versionKey(long id) { return prefix+":{coupon-wallet:"+id+"}:version"; }
    public Lookup read(long id) {
        try {
            String before=redis.opsForValue().get(versionKey(id));
            String json=redis.opsForValue().get(dataKey(id));
            String after=redis.opsForValue().get(versionKey(id));
            String version=before==null ? "0" : before;
            if(!version.equals(after==null ? "0" : after)) return new Lookup(after==null?"0":after,null);
            if(json==null) return new Lookup(version,null);
            Envelope cached=mapper.readValue(json,Envelope.class);
            return new Lookup(version,version.equals(cached.version()) ? cached.value() : null);
        } catch(RuntimeException error) {
            log.debug("쿠폰함 캐시 조회 실패: DB로 조회합니다.",error);
            return new Lookup(null,null);
        }
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    public void put(long id,String version,List<CouponService.CouponView> value) {
        if(version==null) return;
        try {
            String json=mapper.writeValueAsString(new Envelope(version,value));
            redis.execute(new SessionCallback<Object>() {
                public <K,V> Object execute(RedisOperations<K,V> operations) {
                    RedisOperations<String,String> ops=(RedisOperations)operations;
                    boolean active=false, watching=false;
                    try {
                        ops.watch(versionKey(id)); watching=true;
                        String current=ops.opsForValue().get(versionKey(id));
                        if(!version.equals(current==null?"0":current)) { ops.unwatch(); watching=false; return null; }
                        ops.multi(); active=true;
                        ops.opsForValue().set(dataKey(id),json,ttl);
                        var result=ops.exec(); active=false; watching=false;
                        return result; // aborts if a DB commit invalidated this member during the load
                    } catch(RuntimeException error) {
                        if(active) try { ops.discard(); } catch(RuntimeException ignored) { }
                        else if(watching) try { ops.unwatch(); } catch(RuntimeException ignored) { }
                        throw error;
                    }
                }
            });
        } catch(RuntimeException error) { log.debug("쿠폰함 캐시 저장을 건너뜁니다.",error); }
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    public void invalidate(long id) {
        try {
            redis.execute(new SessionCallback<Object>() {
                public <K,V> Object execute(RedisOperations<K,V> operations) {
                    RedisOperations<String,String> ops=(RedisOperations)operations;
                    boolean active=false;
                    try {
                        ops.multi(); active=true;
                        ops.opsForValue().increment(versionKey(id));
                        ops.delete(dataKey(id));
                        var result=ops.exec(); active=false; return result;
                    } catch(RuntimeException error) {
                        if(active) try { ops.discard(); } catch(RuntimeException ignored) { }
                        throw error;
                    }
                }
            });
        } catch(RuntimeException error) {
            // Cache failure must never turn a committed coupon/payment into an application failure.
            log.warn("쿠폰함 캐시 무효화 실패: TTL 내 재조회됩니다.");
        }
    }
    public record Envelope(String version,List<CouponService.CouponView> value) { }
}
