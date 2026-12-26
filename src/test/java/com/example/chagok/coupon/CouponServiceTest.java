package com.example.chagok.coupon;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Optional;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.member.model.entity.MemberEntity;
import org.springframework.web.server.ResponseStatusException;
class CouponServiceTest {
    final CouponEventRepository events=mock(CouponEventRepository.class);
    final MemberCouponRepository coupons=mock(MemberCouponRepository.class);
    final MemberRepository members=mock(MemberRepository.class);
    final CouponService service=new CouponService(events,coupons,members,new NoOpCouponWalletCache());
    final Instant at=Instant.parse("2026-12-01T00:00:00Z");
    @Test void expiryIsExactlySevenDays() {
        var c=new MemberCouponEntity(new CouponEventEntity("event","free",3,at),mock(MemberEntity.class),at);
        assertEquals(at.plusSeconds(7*24*3600),c.getExpiresAt());
    }
    @Test void repeatedIssueDoesNotConsumeAnotherCoupon() {
        var event=new CouponEventEntity("event","free",3,at);
        var existing=new MemberCouponEntity(event,mock(MemberEntity.class),at);
        when(events.lockEvent("event")).thenReturn(Optional.of(event));
        when(coupons.findByEvent_EventIdAndMember_MemberId("event",1L)).thenReturn(Optional.of(existing));
        assertEquals(existing.getCouponCode(),service.issue("event",1L,at));
        assertEquals(0,event.getIssuedQuantity());
        verify(coupons,never()).saveAndFlush(any());
    }
    @Test void expiredAndForeignCouponsCannotBeUsed() {
        var member=mock(MemberEntity.class); when(member.getMemberId()).thenReturn(1L);
        var c=new MemberCouponEntity(new CouponEventEntity("event","free",3,at),member,at);
        when(coupons.lockCoupon(8L)).thenReturn(Optional.of(c));
        assertEquals(403,assertThrows(ResponseStatusException.class,()->service.usable(8L,2L,at)).getStatusCode().value());
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.usable(8L,1L,c.getExpiresAt())).getStatusCode().value());
    }
    @Test void usedCouponCannotBeReusedAndRestoreDoesNotExtendExpiry() {
        var member=mock(MemberEntity.class); when(member.getMemberId()).thenReturn(1L);
        var c=new MemberCouponEntity(new CouponEventEntity("event","free",3,at),member,at);
        when(coupons.lockCoupon(8L)).thenReturn(Optional.of(c));
        c.use(9L,at);
        assertThrows(ResponseStatusException.class,()->service.usable(8L,1L,at));
        service.restore(8L,10L); assertEquals("USED",c.getStatus());
        service.restore(8L,9L); assertEquals("ISSUED",c.getStatus());
        assertEquals(at.plusSeconds(7*24*3600),c.getExpiresAt());
    }
}
