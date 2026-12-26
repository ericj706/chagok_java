package com.example.chagok.coupon;

import java.util.List;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public interface CouponWalletCache {
    record Lookup(String version,List<CouponService.CouponView> value) { }
    Lookup read(long memberId);
    void put(long memberId,String version,List<CouponService.CouponView> value);
    void invalidate(long memberId);

    default void invalidateAfterCommit(long memberId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { invalidate(memberId); }
            });
        } else { invalidate(memberId); }
    }
}
