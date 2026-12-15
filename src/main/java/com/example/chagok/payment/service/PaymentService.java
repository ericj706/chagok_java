package com.example.chagok.payment.service;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.model.entity.NotificationType;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.payment.model.dto.FeeDto;
import com.example.chagok.payment.model.dto.PaymentDto;
import com.example.chagok.payment.model.dto.PaymentReadyDto;
import com.example.chagok.payment.model.entity.FeePolicyEntity;
import com.example.chagok.payment.model.entity.PaymentEntity;
import com.example.chagok.payment.model.entity.PaymentStatus;
import com.example.chagok.payment.repository.FeePolicyRepository;
import com.example.chagok.payment.repository.PaymentRepository;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.repository.RegisterRepository;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

// 앱 사전 정산: 요금 조회 → 결제 준비(READY) → 토스 결제창 → 승인(DONE)
// 승인은 orderId 기준으로 한 번만 처리합니다 (멱등).
@Service
@RequiredArgsConstructor
public class PaymentService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PaymentRepository paymentRepository;
    private final FeePolicyRepository feePolicyRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final RegisterRepository registerRepository;
    private final MemberRepository memberRepository;
    private final AccessChecker accessChecker;
    private final FeeCalculator feeCalculator;
    private final TossPaymentsClient tossPaymentsClient;
    private final NotificationService notificationService; // 미정산 출차 관리자 알림
    private final TransactionTemplate transactionTemplate; // confirm을 단계별 트랜잭션으로 나누기 위해

    // 회원: 내 차량들의 진행 중 주차 기록 + 지금 요금
    @Transactional(readOnly = true)
    public List<FeeDto> getMyParking(LoginUser loginUser) {
        MemberEntity member = findLoginMember(loginUser);
        List<Long> vehicleIds = registerRepository.findAllByMember_MemberId(member.getMemberId()).stream()
                .map(register -> register.getVehicle().getVehicleId())
                .toList();
        if (vehicleIds.isEmpty()) {
            return List.of();
        }
        LocalDateTime now = now();
        return parkingRecordRepository.findOpenRecordsByVehicles(vehicleIds).stream()
                .map(record -> quote(record, member, now))
                .toList();
    }

    // 회원: 주차 기록 하나의 지금 요금
    @Transactional(readOnly = true)
    public FeeDto getFee(LoginUser loginUser, Long recordId) {
        MemberEntity member = findLoginMember(loginUser);
        return quote(findMyOpenRecord(member, recordId), member, now());
    }

    // 회원: 결제 준비 - 금액은 서버가 계산하고, 주문번호를 발급해 READY로 저장
    @Transactional
    public PaymentReadyDto ready(LoginUser loginUser, Long recordId) {
        MemberEntity member = findLoginMember(loginUser);
        ParkingRecordEntity record = findMyOpenRecord(member, recordId);

        if (paymentRepository.existsByRecord_RecordIdAndStatus(recordId, PaymentStatus.PROCESSING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 주차 기록은 결제 승인 중입니다. 잠시 후 다시 확인해 주세요.");
        }

        LocalDateTime now = now();
        FeeDto fee = quote(record, member, now);
        if (fee.getAmount() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결제할 금액이 없습니다. 바로 출차할 수 있어요.");
        }

        // 결제창을 열었다가 닫은 이전 READY는 FAILED로 정리 (한 기록에 진행 중 결제는 하나만)
        paymentRepository.expireReady(recordId, now);

        PaymentEntity payment = paymentRepository.save(PaymentEntity.builder()
                .orderId("CHAGOK-" + UUID.randomUUID())           // 토스 주문번호 규칙: 영문·숫자·-·_ 6~64자
                .orderName("차곡 주차요금 " + fee.getPlateNumber())
                .record(record)
                .member(member)
                .amount(fee.getAmount())
                .paidUntil(now)                                    // 이 시각까지의 요금
                .status(PaymentStatus.READY)
                .build());
        return PaymentReadyDto.from(payment, "member-" + member.getMemberId());
    }

    // 회원: 결제 승인 (트랜잭션을 일부러 나눔: 토스 호출은 트랜잭션 밖)
    public PaymentDto confirm(LoginUser loginUser, String paymentKey, String orderId, Integer amount) {
        MemberEntity member = findLoginMember(loginUser);
        PaymentEntity payment = findMyPayment(member, orderId);

        if (payment.isDone()) {
            return PaymentDto.from(payment); // 같은 요청이 다시 와도 저장된 결과 그대로 (멱등)
        }
        if (amount == null || !payment.getAmount().equals(amount)) {
            transactionTemplate.executeWithoutResult(status -> failIfReady(orderId, "결제 금액 불일치"));
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결제 금액이 맞지 않습니다.");
        }

        // 1단계: READY → PROCESSING (동시에 와도 1을 받는 요청 하나만 진행)
        Integer changed = transactionTemplate.execute(status -> paymentRepository.markProcessing(orderId, now()));
        if (changed == null || changed == 0) {
            PaymentEntity latest = findMyPayment(member, orderId);
            if (latest.isDone()) {
                return PaymentDto.from(latest);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리 중이거나 끝난 결제입니다.");
        }

        // 2단계: 토스 승인 요청 (DB 트랜잭션 밖)
        TossPaymentsClient.ConfirmResult result;
        try {
            result = tossPaymentsClient.confirm(paymentKey, orderId, amount);
        } catch (TossPaymentsClient.TossPaymentException e) {
            // 토스가 거절함 (카드 한도, 잘못된 키 등) → 돈이 빠지지 않았으므로 FAILED
            transactionTemplate.executeWithoutResult(status ->
                    paymentRepository.findByOrderId(orderId).ifPresent(p -> p.markFailed(e.getCode() + ": " + e.getMessage())));
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "결제 승인에 실패했습니다. " + e.getMessage());
        } catch (RuntimeException e) {
            // 응답을 못 받음 (타임아웃 등) → 토스에서는 승인됐을 수도 있어서 PROCESSING으로 둠
            // 나중에 복구 작업이 토스에 주문번호로 조회해서 DONE 또는 FAILED로 맞춤
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "결제 결과를 확인하고 있습니다. 잠시 후 결제 내역을 확인해 주세요.");
        }

        // 3단계: DONE 저장 + 주차 기록을 정산 완료로
        return transactionTemplate.execute(status -> {
            PaymentEntity done = paymentRepository.findByOrderId(orderId).orElseThrow();
            done.markDone(result.paymentKey(), result.approvedAt());
            done.getRecord().setPaymentState(PaymentState.PAID);
            return PaymentDto.from(done);
        });
    }

    // 회원: 결제창 실패·취소 (READY일 때만 FAILED로)
    @Transactional
    public PaymentDto fail(LoginUser loginUser, String orderId, String code, String message) {
        MemberEntity member = findLoginMember(loginUser);
        PaymentEntity payment = findMyPayment(member, orderId);
        if (payment.getStatus() == PaymentStatus.READY) {
            payment.markFailed(code + ": " + message);
        }
        return PaymentDto.from(payment);
    }

    // 회원: 내 결제 내역
    @Transactional(readOnly = true)
    public List<PaymentDto> getMyPayments(LoginUser loginUser) {
        MemberEntity member = findLoginMember(loginUser);
        return paymentRepository.findMyPayments(member.getMemberId()).stream()
                .map(PaymentDto::from)
                .toList();
    }

    // 관리자: 담당 지점의 하루 결제 내역 (date 없으면 오늘)
    @Transactional(readOnly = true)
    public List<PaymentDto> getBranchPayments(LoginUser loginUser, LocalDate date) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        LocalDate day = (date != null) ? date : LocalDate.now(SEOUL);
        return paymentRepository.findBranchPayments(admin.getBranch().getBranchId(),
                        day.atStartOfDay(), day.plusDays(1).atStartOfDay(), null).stream()
                .map(PaymentDto::from)
                .toList();
    }

    // 출차 인식 때 정산 확인 (ParkingRecordService.exit에서 호출, 같은 트랜잭션 안)
    // 차량 주인 회원의 등급으로 무료 시간을 계산하고, 결제·유예 시간을 확인해서 기록에 정산 상태와 요금을 남김
    public String settleOnExit(ParkingRecordEntity record, LocalDateTime now) {
        MemberEntity owner = registerRepository
                .findFirstByVehicle_VehicleIdOrderByRegisteredAtAsc(record.getVehicle().getVehicleId())
                .map(RegisterEntity::getMember)
                .orElse(null);                                  // 비회원 차량
        FeeDto fee = quote(record, owner, now);
        int paid = paymentRepository.sumDoneAmount(record.getRecordId());
        record.setFeeAmount(paid + fee.getAmount());            // 최종 요금 = 낸 돈 + 안 낸 돈

        if (fee.getAmount() == 0) {
            record.setPaymentState(paid > 0 ? PaymentState.PAID : PaymentState.FREE);
            return paid > 0 ? "정산 완료 출차" : "무료 출차";
        }
        record.setPaymentState(PaymentState.UNPAID);
        String result = paid > 0
                ? "추가 요금 " + fee.getAmount() + "원 (미정산)"
                : "미정산 출차 " + fee.getAmount() + "원";
        // 관리자 알림 (커밋된 뒤 SSE로 전송됨)
        notificationService.notifyBranchAdmins(record.getBranch().getBranchId(), NotificationType.NEEDS_CHECK,
                fee.getPlateNumber() + " 차량이 정산하지 않고 출차했습니다 (" + result + ")", record.getRecordId());
        return result;
    }

    // ---------- 내부에서만 쓰는 메서드 ----------

    // 요금 계산: 지점 요금 규칙 + 이미 낸 금액을 빼고 낼 금액 계산
    private FeeDto quote(ParkingRecordEntity record, MemberEntity member, LocalDateTime now) {
        // 지점 요금 규칙이 DB에 없으면 기본 요금으로 계산 (SQL을 안 넣어도 바로 정산 가능)
        FeePolicyEntity policy = feePolicyRepository.findByBranch_BranchId(record.getBranch().getBranchId())
                .orElseGet(() -> defaultPolicy(record.getBranch()));
        int alreadyPaid = paymentRepository.sumDoneAmount(record.getRecordId());

        // 결제 후 출차 유예 시간 안이면 결제한 시각 기준으로 계산 → 추가 요금 0원 (정산 완료)
        // 유예 시간이 지나면 지금 기준으로 계산해서 그동안의 추가 요금만 받음
        LocalDateTime calcAt = paymentRepository
                .findFirstByRecord_RecordIdAndStatusOrderByPaidUntilDesc(record.getRecordId(), PaymentStatus.DONE)
                .map(PaymentEntity::getPaidUntil)
                .filter(paidUntil -> !now.isAfter(paidUntil.plusMinutes(policy.getExitGraceMinutes())))
                .orElse(now);
        return feeCalculator.calculate(record, member, policy, calcAt, alreadyPaid);
    }

    // 기본 요금 (DB에 저장하지 않고 계산에만 사용)
    // 회차 30분 무료 / 10분당 1,000원 / 하루 최대 30,000원 / 결제 후 15분 유예 / 일반 회원 60분, VIP 120분 무료
    private FeePolicyEntity defaultPolicy(BranchEntity branch) {
        return FeePolicyEntity.builder()
                .branch(branch)
                .graceFreeMinutes(30)
                .unitMinutes(10)
                .unitPrice(1000)
                .dailyMax(30000)
                .exitGraceMinutes(15)
                .memberFreeMinutes(60)
                .vipFreeMinutes(120)
                .build();
    }

    // 로그인한 회원 (관리자는 결제 불가)
    private MemberEntity findLoginMember(LoginUser loginUser) {
        accessChecker.requireLogin(loginUser);
        if (!loginUser.isMember()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "회원만 이용할 수 있습니다.");
        }
        return memberRepository.findById(loginUser.id())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "회원 정보를 찾을 수 없습니다."));
    }

    // 내 등록 차량의 아직 출차하지 않은 기록만
    private ParkingRecordEntity findMyOpenRecord(MemberEntity member, Long recordId) {
        ParkingRecordEntity record = parkingRecordRepository.findById(recordId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주차 기록을 찾을 수 없습니다."));
        boolean mine = registerRepository.existsByMember_MemberIdAndVehicle_VehicleId(
                member.getMemberId(), record.getVehicle().getVehicleId());
        if (!mine) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "내 차량의 주차 기록만 결제할 수 있습니다.");
        }
        if (record.getExitTime() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이미 출차한 기록입니다.");
        }
        return record;
    }

    // 내 결제만
    private PaymentEntity findMyPayment(MemberEntity member, String orderId) {
        PaymentEntity payment = paymentRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "결제 정보를 찾을 수 없습니다."));
        if (!payment.getMember().getMemberId().equals(member.getMemberId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "내 결제만 처리할 수 있습니다.");
        }
        return payment;
    }

    private void failIfReady(String orderId, String reason) {
        paymentRepository.findByOrderId(orderId)
                .filter(p -> p.getStatus() == PaymentStatus.READY)
                .ifPresent(p -> p.markFailed(reason));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(SEOUL);
    }
}