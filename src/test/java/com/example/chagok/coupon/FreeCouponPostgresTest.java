package com.example.chagok.coupon;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.event.config.EventConfig;
import com.example.chagok.event.repository.*;
import com.example.chagok.event.config.EventQueueStartup;
import com.example.chagok.event.service.*;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.payment.service.*;

/** Runs only on a disposable database created by verify_postgres.py; never the application DB. */
@EnabledIfEnvironmentVariable(named="COUPON_TEST_DB_URL", matches=".+/chagok_coupon_verify_[a-z0-9_]+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FreeCouponPostgresTest {
    @TestConfiguration(proxyBeanMethods=false)
    @EnableAutoConfiguration @EntityScan("com.example.chagok")
    @EnableJpaRepositories("com.example.chagok") @EnableJpaAuditing
    @Import({CouponService.class,PaymentService.class,FeeCalculator.class,AccessChecker.class,
        InMemoryEventRepository.class,RedisEventRepository.class,RedisCouponWalletCache.class,
        EventWorker.class,EventStreamService.class,EventConfig.class,EventQueueStartup.class})
    static class TestApp {
        @Bean NotificationService notificationService() { return mock(NotificationService.class); }
        @Bean TossPaymentsClient tossPaymentsClient() { return mock(TossPaymentsClient.class); }
    }
    ConfigurableApplicationContext context;
    JdbcTemplate jdbc;
    CouponService coupons;
    PaymentService payments;
    boolean redisMode=System.getenv("COUPON_TEST_REDIS_PORT")!=null;
    @BeforeAll void open() {
        String url=System.getenv("COUPON_TEST_DB_URL");
        assertTrue(url.matches("jdbc:postgresql://localhost:5432/chagok_coupon_verify_[a-z0-9_]+"));
        context=new SpringApplicationBuilder(TestApp.class).web(WebApplicationType.NONE).run(
            "--spring.datasource.url="+url,
            "--spring.datasource.username="+System.getenv("COUPON_TEST_DB_USER"),
            "--spring.datasource.password="+System.getenv("COUPON_TEST_DB_PASSWORD"),
            "--spring.config.import=", "--spring.sql.init.mode=never",
            "--spring.jpa.hibernate.ddl-auto=update", "--spring.jpa.open-in-view=false",
            "--app.event.demo-processing-ms=0", "--spring.main.banner-mode=off",
            "--app.event.queue-store="+(redisMode?"redis":"memory"),
            "--app.coupon.wallet-cache.enabled="+redisMode,
            "--app.coupon.wallet-cache.ttl-seconds=60",
            "--app.event.redis-prefix=coupon-pg-test-"+UUID.randomUUID(),
            "--spring.data.redis.host=localhost", "--spring.data.redis.port="+(redisMode?System.getenv("COUPON_TEST_REDIS_PORT"):"6379"),
            "--spring.data.redis.username=", "--spring.data.redis.password=", "--spring.data.redis.ssl.enabled=false");
        jdbc=context.getBean(JdbcTemplate.class);
        coupons=context.getBean(CouponService.class);
        payments=context.getBean(PaymentService.class);
    }
    @AfterAll void close() { if(context!=null) context.close(); }
    record Fixture(long member,long record) {
        LoginUser user() { return new LoginUser(member,"ROLE_MEMBER"); }
    }
    Fixture fixture() {
        String suffix=UUID.randomUUID().toString().substring(0,8);
        Long branch=jdbc.queryForObject("insert into branch(branch_code,name,open_time,close_time,status,updated_at) values(?,?,'10:00','22:00','OPERATING',now()) returning branch_id",Long.class,"T"+suffix,"test");
        Long member=jdbc.queryForObject("insert into member(login_id,password,name,grade,status,updated_at) values(?,'test','test','NORMAL','ACTIVE',now()) returning member_id",Long.class,"test"+suffix);
        Long vehicle=jdbc.queryForObject("insert into vehicle(plate_number,vehicle_type,updated_at) values(?,'NORMAL',now()) returning vehicle_id",Long.class,"test"+suffix);
        jdbc.update("insert into register(member_id,vehicle_id,registered_at,status) values(?,?,now(),'APPROVED')",member,vehicle);
        Long record=jdbc.queryForObject("insert into parking_record(branch_id,vehicle_id,entry_time,status,payment_state,updated_at) values(?, ?, ?, 'PARKED','UNPAID',now()) returning record_id",Long.class,branch,vehicle,LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusHours(4));
        return new Fixture(member,record);
    }
    String event(int count) {
        String id=UUID.randomUUID().toString();
        coupons.createEvent(id,"free",count,Instant.now()); return id;
    }
    long issue(String event,Fixture f) {
        coupons.issue(event,f.member(),Instant.now());
        return jdbc.queryForObject("select coupon_id from member_coupon where event_id=? and member_id=?",Long.class,event,f.member());
    }
    @Test void queueWorkerPersistsBeforeReportingIssued() throws Exception {
        Fixture f=fixture();
        var repository=context.getBean(EventRepository.class);
        var worker=context.getBean(EventWorker.class);
        var streams=context.getBean(EventStreamService.class);
        var emitter=streams.subscribe(f.member());
        repository.start("free queue",1); repository.join(f.member()); worker.signal();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        while(!repository.getStatus(f.member()).status().name().equals("ISSUED") && System.nanoTime()<deadline) Thread.sleep(20);
        assertEquals("ISSUED",repository.getStatus(f.member()).status().name());
        assertEquals(1,coupons.mine(f.user()).size());
        assertEquals(coupons.mine(f.user()).getFirst().couponCode(),repository.getStatus(f.member()).couponCode());
        emitter.complete();
    }
    @Test void freeSettlementSurvivesReloadAndHasExitGrace() {
        Fixture f=fixture(); long coupon=issue(event(1),f);
        int before=payments.getFee(f.user(),f.record()).getAmount(); assertTrue(before>0);
        if(redisMode) assertEquals("ISSUED",coupons.mine(f.user()).getFirst().status());
        var ready=payments.ready(f.user(),f.record(),coupon);
        if(redisMode) assertEquals("USED",coupons.mine(f.user()).getFirst().status());
        assertTrue(ready.isSettled()); assertEquals(0,ready.getAmount()); assertEquals(before,ready.getDiscountAmount());
        assertEquals("USED",jdbc.queryForObject("select status from member_coupon where coupon_id=?",String.class,coupon));
        assertEquals(0,payments.getFee(f.user(),f.record()).getAmount());
        assertEquals(ready.getOrderId(),payments.ready(f.user(),f.record(),coupon).getOrderId());
        assertEquals(1,jdbc.queryForObject("select count(*) from payment where record_id=?",Integer.class,f.record()));
        jdbc.update("update payment set paid_until=paid_until-interval '30 minutes' where order_id=?",ready.getOrderId());
        jdbc.update("update parking_record set entry_time=entry_time-interval '10 minutes' where record_id=?",f.record());
        assertTrue(payments.getFee(f.user(),f.record()).getAmount()>0);
        verifyNoInteractions(context.getBean(TossPaymentsClient.class));
    }
    @Test void sameCouponCannotPayTwoRecordsConcurrently() throws Exception {
        Fixture first=fixture(); Fixture second=fixture();
        jdbc.update("insert into register(member_id,vehicle_id,registered_at,status) select ?,vehicle_id,now(),'APPROVED' from parking_record where record_id=?",first.member(),second.record());
        long coupon=issue(event(1),first);
        var executor=Executors.newFixedThreadPool(2); var start=new CountDownLatch(1);
        try {
            List<Future<Boolean>> results=new ArrayList<>();
            for(long record:List.of(first.record(),second.record())) results.add(executor.submit(()->{
                start.await();
                try { payments.ready(first.user(),record,coupon); return true; }
                catch(ResponseStatusException ex) { assertEquals(409,ex.getStatusCode().value()); return false; }
            }));
            start.countDown(); int success=0;
            for(var result:results) if(result.get(20,TimeUnit.SECONDS)) success++;
            assertEquals(1,success);
            assertEquals(1,jdbc.queryForObject("select count(*) from payment where member_coupon_id=? and status='DONE'",Integer.class,coupon));
        } finally { executor.shutdownNow(); }
    }
    @Test void expiredAndForeignCouponLeaveNoPayment() {
        Fixture f=fixture(); Fixture other=fixture(); long coupon=issue(event(1),f);
        assertEquals(403,assertThrows(ResponseStatusException.class,()->payments.ready(other.user(),other.record(),coupon)).getStatusCode().value());
        jdbc.update("update member_coupon set expires_at=now()-interval '1 second' where coupon_id=?",coupon);
        assertEquals(409,assertThrows(ResponseStatusException.class,()->payments.ready(f.user(),f.record(),coupon)).getStatusCode().value());
        assertEquals(0,jdbc.queryForObject("select count(*) from payment where record_id=?",Integer.class,f.record()));
    }
    @Test void databaseFailureRollsBackCouponAndPaymentTogether() {
        Fixture f=fixture(); long coupon=issue(event(1),f);
        String cachedBefore=redisMode?context.getBean(org.springframework.data.redis.core.StringRedisTemplate.class)
            .opsForValue().get(context.getBean(RedisCouponWalletCache.class).versionKey(f.member())):null;
        if(redisMode) coupons.mine(f.user());
        String constraint="test_coupon_rollback_"+f.member();
        jdbc.execute("alter table payment add constraint "+constraint+" check(member_id<>"+f.member()+" or status<>'DONE')");
        try {
            assertThrows(RuntimeException.class,()->payments.ready(f.user(),f.record(),coupon));
            assertEquals("ISSUED",jdbc.queryForObject("select status from member_coupon where coupon_id=?",String.class,coupon));
            assertEquals(0,jdbc.queryForObject("select count(*) from payment where record_id=?",Integer.class,f.record()));
            if(redisMode) {
                assertEquals("ISSUED",coupons.mine(f.user()).getFirst().status());
                assertEquals(cachedBefore,context.getBean(org.springframework.data.redis.core.StringRedisTemplate.class)
                    .opsForValue().get(context.getBean(RedisCouponWalletCache.class).versionKey(f.member())));
            }
        } finally { jdbc.execute("alter table payment drop constraint "+constraint); }
    }
    @Test void issuanceStockAndMemberUniquenessAreStoredInDatabase() throws Exception {
        String event=event(2); var executor=Executors.newFixedThreadPool(4);
        var start=new CountDownLatch(1); List<Future<Boolean>> requests=new ArrayList<>();
        try {
            for(int i=0;i<4;i++) {
                var f=fixture();
                requests.add(executor.submit(()->{
                    start.await();
                    try { coupons.issue(event,f.member(),Instant.now()); return true; }
                    catch(ResponseStatusException ex) { assertEquals(409,ex.getStatusCode().value()); return false; }
                }));
            }
            start.countDown(); int issued=0;
            for(var request:requests) if(request.get(20,TimeUnit.SECONDS)) issued++;
            assertEquals(2,issued);
            assertEquals(2,jdbc.queryForObject("select issued_quantity from coupon_event where event_id=?",Integer.class,event));
            Long member=jdbc.queryForObject("select member_id from member_coupon where event_id=? limit 1",Long.class,event);
            coupons.issue(event,member,Instant.now());
            assertEquals(2,jdbc.queryForObject("select count(*) from member_coupon where event_id=?",Integer.class,event));
        } finally { executor.shutdownNow(); }
    }
    @Test void repeatedWalletReadSkipsCouponQueryButStillChecksMemberStatus() {
        Assumptions.assumeTrue(redisMode);
        Fixture f=fixture(); issue(event(1),f);
        var stats=context.getBean(jakarta.persistence.EntityManagerFactory.class)
            .unwrap(org.hibernate.SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear(); assertEquals(1,coupons.mine(f.user()).size()); long cold=stats.getPrepareStatementCount();
            stats.clear(); assertEquals(1,coupons.mine(f.user()).size()); long warm=stats.getPrepareStatementCount();
            assertTrue(cold>warm,"warm reads must avoid the coupon query"); assertEquals(1,warm,"account state is still queried");
            System.out.println("WALLET_SQL cold="+cold+" warm="+warm);
            jdbc.update("update member set status='DORMANT' where member_id=?",f.member());
            assertEquals(403,assertThrows(ResponseStatusException.class,()->coupons.mine(f.user())).getStatusCode().value());
        } finally { stats.setStatisticsEnabled(false); }
    }
    @Test void issueInvalidatesEmptyWalletAndRestoreInvalidatesUsedWalletAfterCommit() {
        Assumptions.assumeTrue(redisMode);
        Fixture f=fixture(); assertTrue(coupons.mine(f.user()).isEmpty());
        long coupon=issue(event(1),f); assertEquals("ISSUED",coupons.mine(f.user()).getFirst().status());
        var ready=payments.ready(f.user(),f.record(),coupon); assertEquals("USED",coupons.mine(f.user()).getFirst().status());
        Long payment=jdbc.queryForObject("select payment_id from payment where order_id=?",Long.class,ready.getOrderId());
        var tx=new org.springframework.transaction.support.TransactionTemplate(context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        tx.executeWithoutResult(status->{
            coupons.restore(coupon,payment);
            assertEquals("USED",context.getBean(CouponWalletCache.class).read(f.member()).value().getFirst().status(),"invalidation must wait for commit");
            jdbc.update("update payment set status='CANCELED' where payment_id=?",payment);
        });
        assertEquals("ISSUED",coupons.mine(f.user()).getFirst().status());
    }

}
