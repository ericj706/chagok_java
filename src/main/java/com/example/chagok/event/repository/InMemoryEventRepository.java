package com.example.chagok.event.repository;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Repository;

import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.model.EventEndReason;
import com.example.chagok.event.model.EventOperationException;
import com.example.chagok.event.model.EventOperationException.Reason;
import com.example.chagok.event.model.EventStatus;
import com.example.chagok.event.model.QueueStatus;
import com.example.chagok.event.model.dto.EventResponse;
import com.example.chagok.event.model.dto.QueueResponse;

@Repository
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="app.event.queue-store", havingValue="memory", matchIfMissing=true)
public class InMemoryEventRepository implements EventRepository {
    private final com.example.chagok.coupon.CouponService coupons;
    private final EventProperties properties;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final ReentrantLock lifecycleLock = new ReentrantLock();
    private final Condition workChanged = lock.newCondition();
    private final ArrayBlockingQueue<Participation> queue;
    // Map을 포함한 모든 상태는 같은 lock 안에서만 읽고 수정합니다.
    private final Map<Long, Participation> participants = new HashMap<>();
    // 처리 중인 신청도 외부에는 WAITING으로 유지하여 기존 앱과 API 계약을 유지합니다.
    private final Map<Long, Participation> processing = new LinkedHashMap<>();
    private EventStatus eventStatus = EventStatus.READY;
    private EventEndReason endReason;
    private String eventId;
    private String name;
    private int totalQuantity;
    private int issuedQuantity;
    private long nextTicketNumber;
    private long revision;
    private Instant startedAt;
    private Instant endedAt;

    public InMemoryEventRepository(EventProperties properties, @Qualifier("eventClock") Clock clock, com.example.chagok.coupon.CouponService coupons) {
        this.coupons = coupons;
        this.properties = properties;
        this.clock = clock;
        name = properties.defaultName();
        totalQuantity = properties.defaultQuantity();
        queue = new ArrayBlockingQueue<>(properties.queueCapacity());
    }

    @Override
    public EventResponse start(String eventName, int quantity) {
        if (eventName == null || eventName.isBlank() || quantity < 1 || quantity > 100_000) {
            throw new IllegalArgumentException("이벤트 이름과 수량이 올바르지 않습니다.");
        }
        lifecycleLock.lock();
        try {
            lock.lock();
            try {
                if (eventStatus == EventStatus.OPEN) return eventSnapshot();
                if (processing.values().stream().anyMatch(value -> value.issuing)) {
                    throw new EventOperationException(Reason.NOT_WAITING, "발급 확정 중입니다. 완료 후 새 이벤트를 시작해주세요.");
                }
            } finally { lock.unlock(); }
            String newId = UUID.randomUUID().toString();
            Instant at = clock.instant();
            coupons.createEvent(newId, eventName, quantity, at); // DB I/O never holds the queue lock
            lock.lock();
            try {
                queue.clear(); processing.clear(); participants.clear();
                eventId=newId; name=eventName; totalQuantity=quantity; issuedQuantity=0;
                nextTicketNumber=0; eventStatus=EventStatus.OPEN; endReason=null;
                startedAt=at; endedAt=null; changed();
                return eventSnapshot();
            } finally { lock.unlock(); }
        } finally { lifecycleLock.unlock(); }
    }

    @Override
    public EventResponse end() {
        lock.lock();
        try {
            if (eventStatus == EventStatus.READY) {
                throw new EventOperationException(Reason.NOT_OPEN, "아직 시작하지 않은 이벤트입니다.");
            }
            if (eventStatus == EventStatus.OPEN) {
                finish(EventEndReason.MANUAL, clock.instant());
                changed();
            }
            return eventSnapshot();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public EventResponse getEvent() {
        lock.lock();
        try {
            return eventSnapshot();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public JoinResult join(long memberId) {
        lock.lock();
        try {
            Participation existing = participants.get(memberId);
            if (existing != null && existing.status != QueueStatus.CANCELLED) {
                return new JoinResult(snapshot(memberId, positions(), eventSnapshot()), false);
            }
            if (eventStatus != EventStatus.OPEN) {
                throw new EventOperationException(Reason.NOT_OPEN, "현재 신청할 수 있는 이벤트가 없습니다.");
            }
            Participation entry = new Participation(memberId, nextTicketNumber + 1, clock.instant());
            if (queue.size() + processing.size() >= properties.queueCapacity() || !queue.offer(entry)) {
                throw new EventOperationException(Reason.QUEUE_FULL, "대기열이 가득 찼습니다. 잠시 후 다시 신청해주세요.");
            }
            nextTicketNumber++;
            participants.put(memberId, entry);
            changed();
            return new JoinResult(snapshot(memberId, positions(), eventSnapshot()), true);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public QueueResponse cancel(long memberId) {
        lock.lock();
        try {
            Participation entry = participants.get(memberId);
            if (entry == null || entry.status == QueueStatus.CANCELLED) {
                return snapshot(memberId, positions(), eventSnapshot());
            }
            if (entry.status == QueueStatus.ISSUED) {
                throw new EventOperationException(Reason.ALREADY_ISSUED, "이미 쿠폰이 발급되어 대기 취소를 할 수 없습니다.");
            }
            if (entry.status != QueueStatus.WAITING) {
                throw new EventOperationException(Reason.NOT_WAITING, "현재 대기 중인 신청이 아닙니다.");
            }
            if (entry.issuing) throw new EventOperationException(Reason.NOT_WAITING, "발급 확정 중에는 취소할 수 없습니다.");
            queue.remove(entry);
            processing.remove(entry.ticketNumber);
            entry.status = QueueStatus.CANCELLED;
            entry.cancelledAt = clock.instant();
            changed();
            return snapshot(memberId, positions(), eventSnapshot());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public QueueResponse getStatus(long memberId) {
        lock.lock();
        try {
            return snapshot(memberId, positions(), eventSnapshot());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Map<Long, QueueResponse> getStatuses(Collection<Long> memberIds) {
        lock.lock();
        try {
            Map<Long, Integer> positions = positions();
            EventResponse event = eventSnapshot();
            Map<Long, QueueResponse> result = new LinkedHashMap<>();
            for (Long memberId : memberIds) {
                result.put(memberId, snapshot(memberId, positions, event));
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<QueueResponse> processNext() {
        return reserveNext().flatMap(this::processNext);
    }

    @Override
    public Optional<WorkItem> reserveNext() {
        lock.lock();
        try {
            if (eventStatus != EventStatus.OPEN || processing.size() >= properties.workerThreads()
                    || issuedQuantity + processing.size() >= totalQuantity) return Optional.empty();
            Participation entry = queue.poll();
            if (entry == null) return Optional.empty();
            processing.put(entry.ticketNumber, entry);
            changed();
            return Optional.of(new WorkItem(eventId, entry.ticketNumber));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void releaseReservation(WorkItem item) {
        lock.lock();
        try {
            if (!item.eventId().equals(eventId)) return;
            Participation entry = processing.get(item.ticketNumber());
            if (entry != null && entry.issuing) return;
            processing.remove(item.ticketNumber());
            if (entry == null || entry.status != QueueStatus.WAITING) return;
            var waiting = new ArrayList<>(queue);
            waiting.add(entry);
            waiting.sort(Comparator.comparingLong(value -> value.ticketNumber));
            queue.clear();
            queue.addAll(waiting);
            changed();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean awaitReady(WorkItem item, long delayMs) throws InterruptedException {
        lock.lockInterruptibly();
        try {
            long remaining = TimeUnit.MILLISECONDS.toNanos(delayMs);
            while (matchesReservation(item) && remaining > 0) {
                // awaitNanos는 기다리는 동안 lock을 놓습니다. 취소/종료/새 회차도 즉시 반영합니다.
                remaining = workChanged.awaitNanos(remaining);
            }
            return matchesReservation(item);
        } finally {
            lock.unlock();
        }
    }

    private boolean matchesReservation(WorkItem item) {
        Participation reserved = processing.get(item.ticketNumber());
        return eventStatus == EventStatus.OPEN && eventId.equals(item.eventId())
                && reserved != null && reserved.status == QueueStatus.WAITING;
    }

    @Override
    public QueueResponse rollbackPending(long memberId, WorkItem item) {
        lock.lock();
        try {
            Participation entry = participants.get(memberId);
            if (item.eventId().equals(eventId) && entry != null && entry.ticketNumber == item.ticketNumber()
                    && entry.status == QueueStatus.WAITING && !entry.issuing) {
                queue.remove(entry);
                processing.remove(entry.ticketNumber);
                entry.status = QueueStatus.CANCELLED;
                entry.cancelledAt = clock.instant();
                changed();
            }
            return snapshot(memberId, positions(), eventSnapshot());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<QueueResponse> processNext(WorkItem item) {
        Participation entry;
        Instant now = clock.instant();
        lock.lock();
        try {
            if (!matchesReservation(item)) return Optional.empty();
            entry=processing.get(item.ticketNumber());
            if (entry.issuing) return Optional.empty();
            entry.issuing=true;
            changed();
        } finally { lock.unlock(); }
        String code;
        try {
            code=coupons.issue(item.eventId(), entry.memberId, now);
        } catch (RuntimeException error) {
            lock.lock();
            try {
                entry.issuing=false;
                if (eventStatus!=EventStatus.OPEN) {
                    processing.remove(entry.ticketNumber);
                    entry.status=QueueStatus.EVENT_ENDED;
                }
                changed();
            } finally { lock.unlock(); }
            throw error;
        }
        lock.lock();
        try {
            processing.remove(item.ticketNumber()); entry.issuing=false;
            entry.status=QueueStatus.ISSUED; entry.issuedAt=now; entry.couponCode=code;
            issuedQuantity++;
            if (issuedQuantity==totalQuantity && eventStatus==EventStatus.OPEN) finish(EventEndReason.SOLD_OUT,now);
            changed();
            return Optional.of(snapshot(entry.memberId,positions(),eventSnapshot()));
        } finally { lock.unlock(); }
    }

    private void finish(EventEndReason reason, Instant now) {
        eventStatus=EventStatus.ENDED; endReason=reason; endedAt=now;
        QueueStatus terminal=reason==EventEndReason.SOLD_OUT ? QueueStatus.SOLD_OUT : QueueStatus.EVENT_ENDED;
        for (Participation entry:queue) entry.status=terminal;
        queue.clear();
        processing.entrySet().removeIf(value -> {
            if (value.getValue().issuing) return false; // committing jobs must report their real DB outcome
            value.getValue().status=terminal;
            return true;
        });
    }

    private void changed() {
        revision++;
        workChanged.signalAll();
    }

    private Map<Long, Integer> positions() {
        Map<Long, Integer> positions = new HashMap<>();
        int position = 1;
        var pending = new ArrayList<>(processing.values());
        pending.addAll(queue);
        pending.sort(Comparator.comparingLong(value -> value.ticketNumber));
        for (Participation entry : pending) {
            positions.put(entry.memberId, position++);
        }
        return positions;
    }

    private EventResponse eventSnapshot() {
        return new EventResponse(eventId, name, eventStatus, endReason, totalQuantity, issuedQuantity,
                totalQuantity - issuedQuantity, queue.size() + processing.size(), properties.queueCapacity(), startedAt, endedAt, revision);
    }

    private QueueResponse snapshot(long memberId, Map<Long, Integer> positions, EventResponse event) {
        Participation entry = participants.get(memberId);
        if (entry == null) {
            return new QueueResponse(event, memberId, QueueStatus.NOT_JOINED, null, null, null,
                    null, null, null, null, revision);
        }
        Integer position = positions.get(memberId);
        return new QueueResponse(event, memberId, entry.status, entry.ticketNumber, position,
                position == null ? null : position - 1, entry.couponCode,
                entry.joinedAt, entry.issuedAt, entry.cancelledAt, revision);
    }

    private static final class Participation {
        private final long memberId;
        private final long ticketNumber;
        private final Instant joinedAt;
        private QueueStatus status = QueueStatus.WAITING;
        private Instant issuedAt;
        private Instant cancelledAt;
        private String couponCode;
        private boolean issuing;

        private Participation(long memberId, long ticketNumber, Instant joinedAt) {
            this.memberId = memberId;
            this.ticketNumber = ticketNumber;
            this.joinedAt = joinedAt;
        }
    }
}
