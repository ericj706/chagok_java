package com.example.chagok.event.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import com.example.chagok.coupon.CouponService;
import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.model.*;

/** The same behavioral contract runs against both memory and a real Redis server. */
class EventRepositoryConcurrencyTest {
    protected final CouponService coupons=mock(CouponService.class);
    protected final EventProperties properties=new EventProperties("free",3,100,3,0,30000,1000,3);
    protected final Clock clock=Clock.systemUTC();
    protected EventRepository repository;
    protected EventRepository create() { return new InMemoryEventRepository(properties,clock,coupons); }
    @BeforeEach void setup() {
        when(coupons.issue(anyString(),anyLong(),any())).thenAnswer(call->"coupon-"+call.getArgument(1));
        repository=create();
    }
    @Test void concurrentDuplicateJoinIsAcceptedOnlyOnce() throws Exception {
        repository.start("free",3);
        try(var pool=Executors.newFixedThreadPool(20)) {
            CountDownLatch start=new CountDownLatch(1); List<Future<EventRepository.JoinResult>> results=new ArrayList<>();
            for(int i=0;i<20;i++) results.add(pool.submit(()->{start.await();return repository.join(1L);}));
            start.countDown(); int accepted=0;
            for(var result:results) {
                var joined=result.get(10,TimeUnit.SECONDS);
                if(joined.newlyQueued()) accepted++;
                assertEquals(1L,joined.status().ticketNumber());
            }
            assertEquals(1,accepted); assertEquals(1,repository.getEvent().waitingCount());
        }
    }
    @Test void fifoReservationsAndParallelCompletionsNeverExceedStock() throws Exception {
        repository.start("free",3);
        for(long i=1;i<=20;i++) repository.join(i);
        var snapshots=repository.getStatuses(java.util.stream.LongStream.rangeClosed(1,20).boxed().toList());
        for(long i=1;i<=20;i++) assertEquals((int)i,snapshots.get(i).position());
        List<EventRepository.WorkItem> items=new ArrayList<>();
        for(int i=1;i<=3;i++) {
            var item=repository.reserveNext().orElseThrow(); assertEquals(i,item.ticketNumber()); items.add(item);
        }
        assertTrue(repository.reserveNext().isEmpty());
        try(var pool=Executors.newFixedThreadPool(3)) {
            var futures=items.stream().map(item->pool.submit(()->repository.processNext(item))).toList();
            for(var result:futures) assertTrue(result.get(10,TimeUnit.SECONDS).isPresent());
        }
        assertEquals(3,repository.getEvent().issuedQuantity());
        assertEquals(EventEndReason.SOLD_OUT,repository.getEvent().endReason());
        for(long i=1;i<=20;i++) assertEquals(i<=3?QueueStatus.ISSUED:QueueStatus.SOLD_OUT,repository.getStatus(i).status());
        verify(coupons,times(3)).issue(anyString(),anyLong(),any());
    }
    @Test void slowDatabaseDoesNotHoldQueueLockAndCommittedJobSurvivesManualEnd() throws Exception {
        repository.start("free",3); repository.join(1);
        var item=repository.reserveNext().orElseThrow();
        CountDownLatch insideDb=new CountDownLatch(1), finishDb=new CountDownLatch(1);
        when(coupons.issue(anyString(),eq(1L),any())).thenAnswer(call->{insideDb.countDown();assertTrue(finishDb.await(10,TimeUnit.SECONDS));return "committed";});
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            var issuing=pool.submit(()->repository.processNext(item));
            assertTrue(insideDb.await(5,TimeUnit.SECONDS));
            pool.submit(()->{
                repository.join(2); assertEquals(QueueStatus.WAITING,repository.getStatus(2).status());
                assertEquals(QueueStatus.CANCELLED,repository.cancel(2).status());
                assertThrows(EventOperationException.class,()->repository.cancel(1));
                repository.end(); assertThrows(EventOperationException.class,()->repository.start("next",3));
            }).get(3,TimeUnit.SECONDS); // would time out with the old lock held across DB I/O
            finishDb.countDown(); assertEquals("committed",issuing.get(5,TimeUnit.SECONDS).orElseThrow().couponCode());
            assertEquals(QueueStatus.ISSUED,repository.getStatus(1).status());
            assertEquals(EventEndReason.MANUAL,repository.getEvent().endReason());
            assertEquals(EventStatus.OPEN,repository.start("next",3).status());
        } finally { finishDb.countDown(); pool.shutdownNow(); }
    }
    @Test void failedDatabaseWriteReleasesReservationWithoutChangingFifoOrder() {
        repository.start("free",3); repository.join(1); repository.join(2);
        var item=repository.reserveNext().orElseThrow();
        when(coupons.issue(anyString(),eq(1L),any())).thenThrow(new IllegalStateException("database unavailable"));
        assertThrows(IllegalStateException.class,()->repository.processNext(item));
        repository.releaseReservation(item);
        assertEquals(0,repository.getEvent().issuedQuantity());
        assertEquals(item,repository.reserveNext().orElseThrow());
        assertEquals(1,repository.getStatus(1).position());
    }
    @Test void cancelledMemberCanRejoinAndOldReservationCannotAffectNewEvent() {
        var old=repository.start("free",3); repository.join(1);
        var item=repository.reserveNext().orElseThrow(); repository.cancel(1); repository.join(1);
        assertEquals(2L,repository.getStatus(1).ticketNumber());
        assertTrue(repository.processNext(item).isEmpty());
        repository.end(); var next=repository.start("next",3); assertNotEquals(old.eventId(),next.eventId());
        repository.join(2); repository.releaseReservation(item);
        assertEquals(QueueStatus.NOT_JOINED,repository.getStatus(1).status());
        assertEquals(1,repository.getStatus(2).position());
    }
}
