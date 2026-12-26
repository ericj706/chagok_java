package com.example.chagok.coupon;
import org.springframework.context.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
@Configuration(proxyBeanMethods=false)
public class CouponCacheConfig {
    @Bean @ConditionalOnProperty(name="app.coupon.wallet-cache.enabled",havingValue="false",matchIfMissing=true)
    CouponWalletCache noOpCouponWalletCache() { return new NoOpCouponWalletCache(); }
}
