package com.example.chagok.coupon;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import lombok.RequiredArgsConstructor;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.member.model.entity.MemberStatus;
@Service @RequiredArgsConstructor
@org.springframework.context.annotation.Import(CouponCacheConfig.class)
public class CouponService {
    private final CouponEventRepository events;
    private final MemberCouponRepository coupons;
    private final MemberRepository members;
    private final CouponWalletCache walletCache;
    @Transactional
    public void createEvent(String id, String name, int quantity, Instant at) {
        events.saveAndFlush(new CouponEventEntity(id, name, quantity, at));
    }
    // The event row lock protects stock; the unique constraint protects one coupon per member.
    @Transactional
    public String issue(String eventId, Long memberId, Instant at) {
        var event=events.lockEvent(eventId).orElseThrow();
        var existing=coupons.findByEvent_EventIdAndMember_MemberId(eventId, memberId);
        if(existing.isPresent()) {
            walletCache.invalidateAfterCommit(memberId);
            return existing.get().getCouponCode();
        }
        if(event.getIssuedQuantity()>=event.getTotalQuantity()) throw conflict("쿠폰이 매진되었습니다.");
        var member=members.findById(memberId).orElseThrow();
        event.issue();
        String code=coupons.saveAndFlush(new MemberCouponEntity(event,member,at)).getCouponCode();
        walletCache.invalidateAfterCommit(memberId);
        return code;
    }
    @Transactional(readOnly=true)
    public List<CouponView> mine(LoginUser user) {
        if(user==null || !user.isMember()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var member=members.findById(user.id()).orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        if(member.getStatus()!=MemberStatus.ACTIVE) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var lookup=walletCache.read(user.id());
        var values=lookup.value();
        if(values==null) {
            values=coupons.findMine(user.id()).stream().map(c->new CouponView(c.getCouponId(),c.getEvent().getName(),
                c.getCouponCode(),c.getStatus(),c.getIssuedAt(),c.getExpiresAt(),c.getUsedAt())).toList();
            walletCache.put(user.id(),lookup.version(),values);
        }
        Instant now=Instant.now();
        return values.stream().map(c->"ISSUED".equals(c.status()) && !now.isBefore(c.expiresAt())
            ? new CouponView(c.couponId(),c.name(),c.couponCode(),"EXPIRED",c.issuedAt(),c.expiresAt(),c.usedAt()) : c).toList();
    }

    @Transactional(readOnly=true)
    public java.util.Optional<String> issuedCode(String eventId,long memberId) {
        return coupons.findByEvent_EventIdAndMember_MemberId(eventId,memberId).map(MemberCouponEntity::getCouponCode);
    }
    @Transactional(readOnly=true)
    public int issuedQuantity(String eventId) { return events.findById(eventId).orElseThrow().getIssuedQuantity(); }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void consume(MemberCouponEntity coupon,Long paymentId,Instant at) {
        coupon.use(paymentId,at);
        walletCache.invalidateAfterCommit(coupon.getMember().getMemberId());
    }

    // Called inside the payment transaction, after locking the parking record.
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public MemberCouponEntity usable(Long id, Long memberId, Instant at) {
        var c=coupons.lockCoupon(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"쿠폰이 없습니다."));
        if(!c.getMember().getMemberId().equals(memberId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"내 쿠폰만 사용할 수 있습니다.");
        if(!c.getStatus().equals("ISSUED") || !at.isBefore(c.getExpiresAt())) throw conflict("이미 사용했거나 만료된 쿠폰입니다.");
        return c;
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void restore(Long id, Long paymentId) {
        var c=coupons.lockCoupon(id).orElseThrow();
        if(paymentId.equals(c.getUsedPaymentId())) {
            c.restore();
            walletCache.invalidateAfterCommit(c.getMember().getMemberId());
        }
    }
    private ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
    public record CouponView(Long couponId,String name,String couponCode,String status,Instant issuedAt,Instant expiresAt,Instant usedAt) {}
}
