package com.example.chagok.coupon;
import java.util.List;
public class NoOpCouponWalletCache implements CouponWalletCache {
    public Lookup read(long memberId) { return new Lookup(null,null); }
    public void put(long memberId,String version,List<CouponService.CouponView> value) { }
    public void invalidate(long memberId) { }
}
