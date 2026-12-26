package com.example.chagok.payment.service;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import java.util.Optional;
import java.time.LocalDateTime;
import com.example.chagok.payment.repository.*;
import com.example.chagok.payment.model.entity.*;
import com.example.chagok.payment.model.dto.FeeDto;
import com.example.chagok.coupon.*;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.register.repository.RegisterRepository;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.service.NotificationService;
import org.springframework.transaction.support.TransactionTemplate;
class FreeCouponPaymentTest {
    final CouponService coupons=mock(CouponService.class);
    final PaymentRepository payments=mock(PaymentRepository.class);
    final FeePolicyRepository policies=mock(FeePolicyRepository.class);
    final ParkingRecordRepository records=mock(ParkingRecordRepository.class);
    final RegisterRepository registers=mock(RegisterRepository.class);
    final MemberRepository members=mock(MemberRepository.class);
    final FeeCalculator calculator=mock(FeeCalculator.class);
    final TossPaymentsClient toss=mock(TossPaymentsClient.class);
    final PaymentService service=new PaymentService(coupons,payments,policies,records,registers,members,
        mock(AccessChecker.class),calculator,toss,mock(NotificationService.class),mock(TransactionTemplate.class));
    final MemberEntity member=mock(MemberEntity.class);
    final ParkingRecordEntity record=mock(ParkingRecordEntity.class);
    final LoginUser user=new LoginUser(1L,"ROLE_MEMBER");
    @BeforeEach void setup() {
        when(member.getMemberId()).thenReturn(1L); when(members.findById(1L)).thenReturn(Optional.of(member));
        var vehicle=mock(VehicleEntity.class); when(vehicle.getVehicleId()).thenReturn(2L);
        var branch=mock(BranchEntity.class); when(branch.getBranchId()).thenReturn(1L);
        when(record.getRecordId()).thenReturn(3L); when(record.getVehicle()).thenReturn(vehicle); when(record.getBranch()).thenReturn(branch);
        when(records.findById(3L)).thenReturn(Optional.of(record)); when(records.lockForSettlement(3L)).thenReturn(Optional.of(record));
        when(registers.existsByMember_MemberIdAndVehicle_VehicleId(1L,2L)).thenReturn(true);
        when(calculator.calculate(eq(record),eq(member),any(),any(),eq(0))).thenReturn(FeeDto.builder().recordId(3L)
            .plateNumber("12가3456").amount(8000).calculatedAt(LocalDateTime.now()).build());
        when(payments.saveAndFlush(any())).thenAnswer(invocation->invocation.getArgument(0));
    }
    @Test void fullDiscountSettlesWithoutCallingPg() {
        var coupon=mock(MemberCouponEntity.class); when(coupons.usable(eq(7L),eq(1L),any())).thenReturn(coupon);
        var result=service.ready(user,3L,7L);
        assertEquals(0,result.getAmount()); assertEquals(8000,result.getDiscountAmount()); assertTrue(result.isSettled());
        verify(coupons).consume(eq(coupon),any(),any()); verifyNoInteractions(toss);
    }
    @Test void noCouponKeepsOriginalPaymentFlow() {
        var result=service.ready(user,3L,null);
        assertEquals(8000,result.getAmount()); assertFalse(result.isSettled());
        verifyNoInteractions(coupons,toss);
    }
    @Test void completedDiscountIsNotChargedAgain() {
        when(payments.sumDoneDiscount(3L)).thenReturn(8000);
        assertEquals(0,service.getFee(user,3L).getAmount());
    }
    @Test void repeatedCouponRequestReturnsSamePayment() {
        var previous=PaymentEntity.builder().member(member).record(record).memberCouponId(7L)
            .orderId("original").amount(0).discountAmount(8000).originalAmount(8000).status(PaymentStatus.DONE).build();
        when(payments.findFirstByRecord_RecordIdAndMemberCouponIdAndStatusOrderByPaidUntilDesc(3L,7L,PaymentStatus.DONE))
            .thenReturn(Optional.of(previous));
        assertEquals("original",service.ready(user,3L,7L).getOrderId());
        verifyNoInteractions(coupons,toss); verify(payments,never()).saveAndFlush(any());
    }
    @Test void alreadyFreeParkingDoesNotConsumeCoupon() {
        when(calculator.calculate(eq(record),eq(member),any(),any(),eq(0)))
            .thenReturn(FeeDto.builder().amount(0).build());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->service.ready(user,3L,7L));
        verifyNoInteractions(coupons,toss);
    }
}
