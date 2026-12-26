package com.example.chagok.event.repository;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

import com.example.chagok.event.model.dto.EventResponse;
import com.example.chagok.event.model.dto.QueueResponse;

// 메모리/Redis 저장소에 공통으로 사용하는 이벤트 계약입니다.
public interface EventRepository {
    EventResponse start(String name, int totalQuantity);
    EventResponse end();
    EventResponse getEvent();
    JoinResult join(long memberId);
    QueueResponse cancel(long memberId);
    QueueResponse getStatus(long memberId);
    Map<Long, QueueResponse> getStatuses(Collection<Long> memberIds);

    // FIFO 예약 → DB 발급 트랜잭션 → 접수 상태 확정. DB I/O 중에는 큐 잠금을 놓습니다.
    Optional<QueueResponse> processNext();

    // FIFO 순서로 신청을 꺼내 쿠폰 한 장을 확보합니다. 확보+발급 수량은 총수량 이하입니다.
    Optional<WorkItem> reserveNext();
    void releaseReservation(WorkItem item);
    boolean awaitReady(WorkItem item, long delayMs) throws InterruptedException;
    Optional<QueueResponse> processNext(WorkItem item);
    QueueResponse rollbackPending(long memberId, WorkItem item);

    // Called at startup before accepting work. Redis implementations recover interrupted reservations.
    default void recoverReservations() { }

    record JoinResult(QueueResponse status, boolean newlyQueued) { }
    record WorkItem(String eventId, long ticketNumber) { }
}
