package com.example.chagok.coupon;
import java.util.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
public interface MemberCouponRepository extends JpaRepository<MemberCouponEntity,Long> {
    Optional<MemberCouponEntity> findByEvent_EventIdAndMember_MemberId(String eventId, Long memberId);
    @Query("select c from MemberCouponEntity c join fetch c.event where c.member.memberId=:id order by c.issuedAt desc")
    List<MemberCouponEntity> findMine(@Param("id") Long id);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select c from MemberCouponEntity c where c.couponId=:id")
    Optional<MemberCouponEntity> lockCoupon(@Param("id") Long id);
}
