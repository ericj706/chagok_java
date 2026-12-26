package com.example.chagok.event.repository;

import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.*;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;
import com.example.chagok.coupon.CouponService;
import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.model.*;
import com.example.chagok.event.model.EventOperationException.Reason;
import com.example.chagok.event.model.dto.*;

/** Single Spring instance only. The local lock serializes compound Redis operations.
 * MULTI/EXEC groups state writes; PostgreSQL transactions remain separate. */
@Repository
@ConditionalOnProperty(name="app.event.queue-store", havingValue="redis")
public class RedisEventRepository implements EventRepository {
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final CouponService coupons;
    private final EventProperties properties;
    private final Clock clock;
    private final ReentrantLock lock=new ReentrantLock();
    private final ReentrantLock lifecycleLock=new ReentrantLock();
    private final Condition changed=lock.newCondition();
    private final String metaKey, membersKey, waitingKey, processingKey;

    public RedisEventRepository(StringRedisTemplate redis,ObjectMapper mapper,CouponService coupons,
            EventProperties properties,@Qualifier("eventClock") Clock clock,
            @Value("${app.event.redis-prefix:chagok}") String prefix) {
        if(prefix.isBlank() || prefix.contains("{") || prefix.contains("}"))
            throw new IllegalArgumentException("Redis prefix must be nonempty and contain no braces");
        this.redis=redis; this.mapper=mapper; this.coupons=coupons; this.properties=properties; this.clock=clock;
        String base=prefix+":{event-queue}:";
        metaKey=base+"meta"; membersKey=base+"members";
        waitingKey=base+"waiting"; processingKey=base+"processing";
    }

    @Override public EventResponse start(String name,int quantity) {
        if(name==null || name.isBlank() || name.length()>100 || quantity<1 || quantity>100_000)
            throw new IllegalArgumentException("이벤트 이름과 수량이 올바르지 않습니다.");
        lifecycleLock.lock();
        try {
            lock.lock();
            try {
                Meta old=meta();
                if(old.status==EventStatus.OPEN) return event(old);
                if(!processing().isEmpty()) throw conflict("발급 확정 중입니다. 완료 후 새 이벤트를 시작해주세요.");
            } finally { lock.unlock(); }
            String id=UUID.randomUUID().toString(); Instant now=clock.instant();
            coupons.createEvent(id,name,quantity,now); // no queue lock during DB I/O
            lock.lock();
            try {
                Meta next=new Meta(); next.eventId=id; next.name=name; next.totalQuantity=quantity;
                next.status=EventStatus.OPEN; next.startedAt=now; next.revision=meta().revision;
                save(next,List.of(),ops -> ops.delete(List.of(membersKey,waitingKey,processingKey)));
                return event(next);
            } finally { lock.unlock(); }
        } finally { lifecycleLock.unlock(); }
    }

    @Override public EventResponse end() {
        lock.lock();
        try {
            Meta m=meta();
            if(m.status==EventStatus.READY) throw new EventOperationException(Reason.NOT_OPEN,"아직 시작하지 않은 이벤트입니다.");
            if(m.status==EventStatus.OPEN) finish(m,EventEndReason.MANUAL,clock.instant(),List.of());
            return event(m);
        } finally { lock.unlock(); }
    }

    @Override public EventResponse getEvent() {
        lock.lock(); try { return event(meta()); } finally { lock.unlock(); }
    }

    @Override public JoinResult join(long memberId) {
        lock.lock();
        try {
            Meta m=meta(); Entry previous=entry(memberId);
            if(previous!=null && previous.status!=QueueStatus.CANCELLED)
                return new JoinResult(snapshot(m,memberId,previous),false);
            if(m.status!=EventStatus.OPEN) throw new EventOperationException(Reason.NOT_OPEN,"현재 신청할 수 있는 이벤트가 없습니다.");
            if(size(waitingKey)+size(processingKey)>=properties.queueCapacity())
                throw new EventOperationException(Reason.QUEUE_FULL,"대기열이 가득 찼습니다. 잠시 후 다시 신청해주세요.");
            Entry e=new Entry(); e.memberId=memberId; e.ticketNumber=++m.nextTicketNumber; e.joinedAt=clock.instant();
            save(m,List.of(e),ops -> ops.opsForZSet().add(waitingKey,member(e),e.ticketNumber));
            return new JoinResult(snapshot(m,memberId,e),true);
        } finally { lock.unlock(); }
    }

    @Override public QueueResponse cancel(long memberId) {
        lock.lock();
        try {
            Meta m=meta(); Entry e=entry(memberId);
            if(e==null || e.status==QueueStatus.CANCELLED) return snapshot(m,memberId,e);
            if(e.status==QueueStatus.ISSUED) throw new EventOperationException(Reason.ALREADY_ISSUED,"이미 쿠폰이 발급되었습니다.");
            if(e.status!=QueueStatus.WAITING || e.issuing) throw conflict("발급 확정 중이거나 대기 중인 신청이 아닙니다.");
            cancel(m,e); return snapshot(m,memberId,e);
        } finally { lock.unlock(); }
    }

    private void cancel(Meta m,Entry e) {
        e.status=QueueStatus.CANCELLED; e.cancelledAt=clock.instant();
        save(m,List.of(e),ops -> { ops.opsForZSet().remove(waitingKey,member(e)); ops.opsForZSet().remove(processingKey,member(e)); });
    }

    @Override public QueueResponse rollbackPending(long memberId,WorkItem item) {
        lock.lock();
        try {
            Meta m=meta(); Entry e=entry(memberId);
            if(Objects.equals(m.eventId,item.eventId()) && e!=null && e.ticketNumber==item.ticketNumber()
                    && e.status==QueueStatus.WAITING && !e.issuing) cancel(m,e);
            return snapshot(m,memberId,e);
        } finally { lock.unlock(); }
    }

    @Override public QueueResponse getStatus(long memberId) {
        return getStatuses(List.of(memberId)).get(memberId);
    }

    @Override public Map<Long,QueueResponse> getStatuses(Collection<Long> memberIds) {
        lock.lock();
        try {
            Meta m=meta(); Map<Long,QueueResponse> result=new LinkedHashMap<>();
            if(memberIds.isEmpty()) return result;
            var ids=new ArrayList<>(new LinkedHashSet<>(memberIds));
            List<Object> values=redis.opsForHash().multiGet(membersKey,ids.stream().map(String::valueOf).map(s->(Object)s).toList());
            List<Entry> entries=values.stream().map(value -> value==null?null:mapper.readValue(value.toString(),Entry.class)).toList();
            Map<Long,Integer> positions=positions(entries);
            EventResponse event=event(m);
            for(int i=0;i<ids.size();i++) {
                result.put(ids.get(i),response(m,ids.get(i),entries.get(i),event,positions.get(ids.get(i))));
            }
            return result;
        } finally { lock.unlock(); }
    }

    @Override public Optional<QueueResponse> processNext() { return reserveNext().flatMap(this::processNext); }

    @Override public Optional<WorkItem> reserveNext() {
        lock.lock();
        try {
            Meta m=meta(); long processing=size(processingKey);
            if(m.status!=EventStatus.OPEN || processing>=properties.workerThreads()
                    || m.issuedQuantity+processing>=m.totalQuantity) return Optional.empty();
            Set<String> head=redis.opsForZSet().range(waitingKey,0,0);
            if(head==null || head.isEmpty()) return Optional.empty();
            Entry e=entry(Long.parseLong(head.iterator().next()));
            if(e==null || e.status!=QueueStatus.WAITING) throw new IllegalStateException("Redis queue state is inconsistent");
            // Move in one Redis transaction: no destructive pop before the reservation is saved.
            save(m,List.of(),ops -> {
                ops.opsForZSet().remove(waitingKey,member(e));
                ops.opsForZSet().add(processingKey,member(e),e.ticketNumber);
            });
            return Optional.of(new WorkItem(m.eventId,e.ticketNumber));
        } finally { lock.unlock(); }
    }

    @Override public void releaseReservation(WorkItem item) {
        lock.lock();
        try {
            Meta m=meta(); Entry e=reserved(m,item);
            // An issuing entry may already have committed in PostgreSQL. Startup recovery reconciles it.
            if(e==null || e.issuing) return;
            save(m,List.of(),ops -> {
                ops.opsForZSet().remove(processingKey,member(e));
                if(m.status==EventStatus.OPEN && e.status==QueueStatus.WAITING)
                    ops.opsForZSet().add(waitingKey,member(e),e.ticketNumber);
            });
        } finally { lock.unlock(); }
    }

    @Override public boolean awaitReady(WorkItem item,long delayMs) throws InterruptedException {
        lock.lockInterruptibly();
        try {
            long remaining=TimeUnit.MILLISECONDS.toNanos(delayMs);
            while(ready(meta(),item) && remaining>0) remaining=changed.awaitNanos(remaining);
            return ready(meta(),item);
        } finally { lock.unlock(); }
    }

    @Override public Optional<QueueResponse> processNext(WorkItem item) {
        Entry work; Instant now=clock.instant();
        lock.lock();
        try {
            Meta m=meta(); work=reserved(m,item);
            if(m.status!=EventStatus.OPEN || work==null || work.status!=QueueStatus.WAITING || work.issuing)
                return Optional.empty();
            work.issuing=true; save(m,List.of(work),ops -> {});
        } finally { lock.unlock(); }
        String code;
        try {
            code=coupons.issue(item.eventId(),work.memberId,now); // commits BEFORE Redis reports ISSUED
        } catch(RuntimeException error) {
            lock.lock();
            try {
                Meta m=meta(); Entry e=reserved(m,item);
                if(e!=null) {
                    e.issuing=false;
                    if(m.status!=EventStatus.OPEN) e.status=QueueStatus.EVENT_ENDED;
                    save(m,List.of(e),ops -> { if(m.status!=EventStatus.OPEN) ops.opsForZSet().remove(processingKey,member(e)); });
                }
            } catch(RuntimeException stateError) { error.addSuppressed(stateError); }
            finally { lock.unlock(); }
            throw error;
        }
        lock.lock();
        try {
            Meta m=meta(); Entry e=reserved(m,item);
            if(e==null) throw new IllegalStateException("Committed reservation disappeared; recovery is required");
            e.issuing=false; e.status=QueueStatus.ISSUED; e.couponCode=code; e.issuedAt=now;
            m.issuedQuantity++;
            if(m.issuedQuantity==m.totalQuantity && m.status==EventStatus.OPEN)
                finish(m,EventEndReason.SOLD_OUT,now,List.of(e));
            else save(m,List.of(e),ops -> ops.opsForZSet().remove(processingKey,member(e)));
            return Optional.of(snapshot(m,e.memberId,e));
        } finally { lock.unlock(); }
    }

    /** Invoked before workers start, when this instance has no running jobs. Redis must retain its data. */
    @Override public void recoverReservations() {
        lifecycleLock.lock();
        try {
            Meta m=meta();
            if(m.eventId==null) return;
            var recovery=new LinkedHashMap<Long,Entry>();
            // No queue lock during DB lookups; startup runs before accepting requests.
            for(Entry e:processing()) {
                var code=coupons.issuedCode(m.eventId,e.memberId);
                e.issuing=false;
                if(code.isPresent()) { e.status=QueueStatus.ISSUED; e.couponCode=code.get(); e.issuedAt=e.issuedAt==null?clock.instant():e.issuedAt; }
                else e.status=m.status==EventStatus.OPEN?QueueStatus.WAITING:QueueStatus.EVENT_ENDED;
                recovery.put(e.memberId,e);
            }
            m.issuedQuantity=coupons.issuedQuantity(m.eventId);
            lock.lock();
            try {
                if(m.status==EventStatus.OPEN && m.issuedQuantity>=m.totalQuantity)
                    finish(m,EventEndReason.SOLD_OUT,clock.instant(),recovery.values());
                else save(m,recovery.values(),ops -> {
                    ops.delete(processingKey);
                    Set<ZSetOperations.TypedTuple<String>> waiting=new LinkedHashSet<>();
                    for(Entry e:recovery.values()) if(e.status==QueueStatus.WAITING)
                        waiting.add(new DefaultTypedTuple<>(member(e),(double)e.ticketNumber));
                    if(!waiting.isEmpty()) ops.opsForZSet().add(waitingKey,waiting);
                });
            } finally { lock.unlock(); }
        } finally { lifecycleLock.unlock(); }
    }

    private void finish(Meta m,EventEndReason reason,Instant at,Collection<Entry> completed) {
        m.status=EventStatus.ENDED; m.endReason=reason; m.endedAt=at;
        QueueStatus terminal=reason==EventEndReason.SOLD_OUT?QueueStatus.SOLD_OUT:QueueStatus.EVENT_ENDED;
        Map<Long,Entry> updates=new LinkedHashMap<>();
        Set<String> waiting=redis.opsForZSet().range(waitingKey,0,-1);
        for(Entry e:entries(waiting)) { e.status=terminal; updates.put(e.memberId,e); }
        for(Entry e:processing()) if(!e.issuing) { e.status=terminal; updates.put(e.memberId,e); }
        for(Entry e:completed) {
            if(e.status==QueueStatus.WAITING) e.status=terminal;
            updates.put(e.memberId,e);
        }
        save(m,updates.values(),ops -> {
            ops.delete(waitingKey);
            if(!updates.isEmpty()) ops.opsForZSet().remove(processingKey,updates.values().stream().map(this::member).toArray());
        });
    }

    private boolean ready(Meta m,WorkItem item) {
        Entry e=reserved(m,item); return m.status==EventStatus.OPEN && e!=null && e.status==QueueStatus.WAITING;
    }
    private Entry reserved(Meta m,WorkItem item) {
        if(!Objects.equals(m.eventId,item.eventId())) return null;
        Set<String> ids=redis.opsForZSet().rangeByScore(processingKey,item.ticketNumber(),item.ticketNumber());
        return ids==null || ids.isEmpty()?null:entry(Long.parseLong(ids.iterator().next()));
    }
    private List<Entry> processing() {
        return entries(redis.opsForZSet().range(processingKey,0,-1));
    }
    private List<Entry> entries(Set<String> ids) {
        if(ids==null || ids.isEmpty()) return List.of();
        return redis.opsForHash().multiGet(membersKey,ids.stream().map(s->(Object)s).toList()).stream()
            .map(value -> mapper.readValue(Objects.requireNonNull(value).toString(),Entry.class)).toList();
    }
    private Entry entry(long id) {
        Object value=redis.opsForHash().get(membersKey,String.valueOf(id));
        return value==null?null:mapper.readValue(value.toString(),Entry.class);
    }
    private Meta meta() {
        String value=redis.opsForValue().get(metaKey);
        if(value!=null) return mapper.readValue(value,Meta.class);
        // Do not silently start an empty event if only part of the Redis key set was lost/evicted.
        if(Boolean.TRUE.equals(redis.hasKey(waitingKey)) || Boolean.TRUE.equals(redis.hasKey(processingKey)) || Boolean.TRUE.equals(redis.hasKey(membersKey)))
            throw new IllegalStateException("Redis event metadata is missing; restore queue data before continuing");
        Meta m=new Meta(); m.name=properties.defaultName(); m.totalQuantity=properties.defaultQuantity(); return m;
    }
    private long size(String key) { return Objects.requireNonNull(redis.opsForZSet().zCard(key)); }
    private String member(Entry e) { return String.valueOf(e.memberId); }
    private EventResponse event(Meta m) {
        return new EventResponse(m.eventId,m.name,m.status,m.endReason,m.totalQuantity,m.issuedQuantity,
            m.totalQuantity-m.issuedQuantity,(int)(size(waitingKey)+size(processingKey)),properties.queueCapacity(),m.startedAt,m.endedAt,m.revision);
    }
    private QueueResponse snapshot(Meta m,long id,Entry e) { return snapshot(m,id,e,event(m)); }
    private QueueResponse snapshot(Meta m,long id,Entry e,EventResponse event) {
        Integer position=null;
        if(e!=null && e.status==QueueStatus.WAITING) position=(int)(redis.opsForZSet().count(waitingKey,Double.NEGATIVE_INFINITY,e.ticketNumber)
            +redis.opsForZSet().count(processingKey,Double.NEGATIVE_INFINITY,e.ticketNumber));
        return response(m,id,e,event,position);
    }
    private QueueResponse response(Meta m,long id,Entry e,EventResponse event,Integer position) {
        if(e==null) return new QueueResponse(event,id,QueueStatus.NOT_JOINED,null,null,null,null,null,null,null,m.revision);
        return new QueueResponse(event,id,e.status,e.ticketNumber,position,position==null?null:position-1,e.couponCode,e.joinedAt,e.issuedAt,e.cancelledAt,m.revision);
    }
    /** SSE fans out one snapshot per member. Pipeline rank counts to avoid two network trips per subscriber. */
    @SuppressWarnings({"unchecked","rawtypes"})
    private Map<Long,Integer> positions(List<Entry> entries) {
        List<Entry> waiting=entries.stream().filter(e -> e!=null && e.status==QueueStatus.WAITING).toList();
        if(waiting.isEmpty()) return Map.of();
        List<Object> counts=redis.executePipelined(new SessionCallback<Object>() {
            public <K,V> Object execute(RedisOperations<K,V> operations) {
                RedisOperations<String,String> ops=(RedisOperations)operations;
                for(Entry e:waiting) {
                    ops.opsForZSet().count(waitingKey,Double.NEGATIVE_INFINITY,e.ticketNumber);
                    ops.opsForZSet().count(processingKey,Double.NEGATIVE_INFINITY,e.ticketNumber);
                }
                return null;
            }
        });
        Map<Long,Integer> result=new HashMap<>();
        for(int i=0;i<waiting.size();i++) result.put(waiting.get(i).memberId,
            ((Number)counts.get(2*i)).intValue()+((Number)counts.get(2*i+1)).intValue());
        return result;
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    private void save(Meta m,Collection<Entry> entries,Consumer<RedisOperations<String,String>> mutation) {
        m.revision++;
        String json=mapper.writeValueAsString(m); Map<String,String> values=new LinkedHashMap<>();
        for(Entry e:entries) values.put(member(e),mapper.writeValueAsString(e));
        redis.execute(new SessionCallback<Object>() {
            public <K,V> Object execute(RedisOperations<K,V> operations) {
                RedisOperations<String,String> ops=(RedisOperations)operations; boolean active=false;
                try {
                    ops.multi(); active=true;
                    mutation.accept(ops);
                    if(!values.isEmpty()) ops.opsForHash().putAll(membersKey,values);
                    ops.opsForValue().set(metaKey,json);
                    var result=ops.exec(); active=false;
                    if(result==null) throw new IllegalStateException("Redis transaction aborted");
                    return result;
                } catch(RuntimeException error) {
                    if(active) try { ops.discard(); } catch(RuntimeException ignored) { }
                    throw error;
                }
            }
        });
        changed.signalAll();
    }
    private EventOperationException conflict(String message) { return new EventOperationException(Reason.NOT_WAITING,message); }
    public static class Meta {
        public String eventId,name; public EventStatus status=EventStatus.READY; public EventEndReason endReason;
        public int totalQuantity,issuedQuantity; public long nextTicketNumber,revision; public Instant startedAt,endedAt;
    }
    public static class Entry {
        public long memberId,ticketNumber; public QueueStatus status=QueueStatus.WAITING;
        public Instant joinedAt,issuedAt,cancelledAt; public String couponCode; public boolean issuing;
    }
}
