package com.example.chagok.coupon;
import java.util.Optional;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
public interface CouponEventRepository extends JpaRepository<CouponEventEntity,String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select e from CouponEventEntity e where e.eventId=:id")
    Optional<CouponEventEntity> lockEvent(@Param("id") String id);
}
