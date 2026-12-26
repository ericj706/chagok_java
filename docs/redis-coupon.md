# 쿠폰 대기열과 쿠폰함 Redis 적용

## 역할과 흐름

```text
관리자 이벤트 시작 → PostgreSQL coupon_event 생성 → Redis 이벤트 OPEN
회원 신청 → Redis 회원 상태 중복 확인 → 접수번호 부여 → waiting Sorted Set 등록
EventWorker → 선착순 작업 예약(waiting → processing) → 전용 스레드풀(기본 3개)
  → PostgreSQL에서 재고 잠금·중복 확인·쿠폰 저장 및 커밋
  → Redis 접수 상태 ISSUED 확정 → SSE 갱신
회원 쿠폰함 → Redis 조회 캐시 → 없으면 PostgreSQL 조회 후 TTL 캐시
쿠폰 사용 → PostgreSQL 소유자·만료·사용 여부 검사 → 정산과 함께 커밋 → 쿠폰함 캐시 무효화
```

**한 개의 Spring 인스턴스를 전제로 한다.** 대기열은 Redis가 보관하지만, 복합 연산의 순서는 한 JVM의 `ReentrantLock`이 보호한다. Redis를 추가했다는 이유로 다중 서버 동시성이 보장되지는 않는다. 같은 prefix에 두 서버를 동시에 연결하지 않는다. 배포 시에도 이전 서버 종료 후 새 서버를 시작한다. 다중 인스턴스는 Redis 원자 연산/Lua 등으로 접수·예약·종료 프로토콜을 함께 전환하고 SSE 전달도 설계해야 한다.

## 주요 코드

| 파일 | 역할 |
|---|---|
| `event/repository/RedisEventRepository.java` | 대기열, 예약, 접수 상태 및 이벤트 메타데이터. Redis `MULTI/EXEC`로 관련 쓰기를 묶는다. |
| `event/repository/InMemoryEventRepository.java` | Redis 없이 기존 로컬 실행. 동일한 API와 DB 밖의 짧은 잠금 구조를 사용한다. |
| `event/config/EventQueueStartup.java` | 시작 시 처리 중 작업을 DB 이력과 대조하고, 준비 완료 후 워커를 깨운다. |
| `event/service/EventWorker.java` | 기존 전용 스레드풀에 최대 `worker-threads`개를 배정한다. 오류를 무한 반복하지 않는다. |
| `coupon/RedisCouponWalletCache.java` | DTO 목록 캐시, TTL, 버전 검사 및 `WATCH/MULTI/EXEC`로 늦게 도착한 캐시 저장을 차단한다. |
| `coupon/CouponWalletCache.java` | 트랜잭션 커밋 후 무효화. 롤백하면 캐시는 그대로 둔다. |
| `coupon/CouponService.java` | 최종 발급·소유권·만료·사용 검사는 항상 PostgreSQL이 결정한다. |

쿠폰 재고 수와 처리 스레드 수는 별개다. `발급 완료 수 + 처리 중 예약 수 < 총 쿠폰 수`일 때만 다음 작업을 확보한다. FIFO는 **예약 순서**이며 병렬 작업의 완료 순서는 달라질 수 있다. 발급 DB 트랜잭션에서 이벤트 행 잠금과 회원별 유일 제약으로 초과·중복 발급을 다시 방지한다.

SSE 일괄 상태 조회는 회원 상태를 `HMGET`으로 읽고 순위 계산을 pipeline으로 묶어, 회원마다 네트워크 왕복이 추가되는 것을 줄인다. 종료 시 상태 변경과 처리 목록 삭제도 일괄 명령을 사용한다.

## 잠금 범위와 취소

이전에는 대기열 잠금 안에서 DB 발급까지 기다렸다. 이제는 **잠금 → 처리 중 표시 → 잠금 해제 → DB 커밋 → 잠금 → 결과 확정**으로 동작한다. 느린 DB 저장 중에도 다른 회원의 접수·상태 조회·취소를 처리할 수 있다.

DB 저장을 시작하기 전에는 취소할 수 있다. 저장을 시작한 작업은 취소할 수 없고 409를 반환한다. 관리자가 종료해도 저장을 시작한 작업은 실제 DB 결과로 확정한다. 이 작업들이 끝나기 전에는 새 이벤트를 시작할 수 없다.

## Redis 키

`EVENT_REDIS_PREFIX` 기본값은 `chagok`이다. 개발·운영은 서로 다른 prefix를 사용한다.

| 키 | 자료구조와 내용 |
|---|---|
| `<prefix>:{event-queue}:meta` | String JSON: 이벤트 ID, 수량, 상태, 다음 접수번호, revision |
| `<prefix>:{event-queue}:members` | Hash: 회원 ID → 접수 상태 JSON |
| `<prefix>:{event-queue}:waiting` | Sorted Set: 회원 ID, score=서버 접수번호 |
| `<prefix>:{event-queue}:processing` | Sorted Set: 발급 예약된 회원 ID, score=접수번호 |
| `<prefix>:{coupon-wallet:<회원ID>}:data` | DTO JSON, 기본 TTL 5초(설정 가능 1~60초) |
| `<prefix>:{coupon-wallet:<회원ID>}:version` | 캐시 무효화 세대 번호. TTL 없이 유지하여 늦은 쓰기를 구분한다. |

대기열 키에는 TTL을 주지 않는다. 새 이벤트가 시작하면 이전 접수 상태를 교체하며, 이전의 실제 쿠폰 이력은 PostgreSQL에 남는다. 버전 키 수는 회원 수에 비례하므로 메모리 예산에 포함한다. 큐가 있는 Redis에서 키를 임의로 축출하면 안 되므로 `noeviction` 정책과 충분한 용량을 권장한다. prefix 키를 수동 삭제하지 않는다.

## 로컬과 AWS 설정

기본값은 `EVENT_QUEUE_STORE=memory`, `COUPON_WALLET_CACHE_ENABLED=false`이다. 따라서 **현재 로컬 실행에 Redis/Docker 설치는 필요 없다.** Redis 연결만 설정한다고 기능이 바뀌지는 않으며 두 플래그를 켜야 한다.

AWS에 Redis 호환 저장소를 준비한 뒤 Spring 환경 변수에 다음을 설정한다. 실제 암호는 저장소에 커밋하지 않는다. `.env.redis.example`은 참고용이며 자동으로 읽히지 않는다. 로컬에서 쓴다면 필요한 줄만 기존 `.env`에 합친다.

```properties
EVENT_QUEUE_STORE=redis
EVENT_REDIS_PREFIX=chagok-prod
COUPON_WALLET_CACHE_ENABLED=true
COUPON_WALLET_CACHE_TTL_SECONDS=5
REDIS_HOST=<쓰기 가능한 Redis 엔드포인트>
REDIS_PORT=6379
REDIS_USERNAME=<ACL 사용자 이름, 미사용 시 빈 값>
REDIS_PASSWORD=<비밀 저장소로 전달>
REDIS_SSL_ENABLED=true
```

`REDIS_SSL_ENABLED`는 서버의 전송 중 암호화 설정에 맞춘다. Spring 서버가 Redis의 사설 엔드포인트로 접근할 수 있어야 한다. 읽기 전용 replica 엔드포인트를 사용하지 않는다. 이 구현은 단일 Redis 엔드포인트용이며 Cluster 모드 연결 설정은 포함하지 않는다. 기존 `EVENT_DEMO_PROCESSING_MS` 설정은 변경하지 않았고, 시연이 끝나면 `0`으로 설정한다. 기본 워커 수(3), 기존 SSE 주소, React/Flutter API는 유지한다.

## 장애와 복구 범위

- Redis 대기열 모드에서 Redis가 없으면 시작에 실패한다. 실행 중 연결 장애는 접수 API에 503을 반환하며 메모리 대기열로 몰래 전환하지 않는다. 응답이 끊겨 접수 여부가 불명확하면 기존 상태 조회 API를 확인한 뒤 재신청한다. 같은 회원 중복 신청은 한 건으로 취급한다.
- 서버가 재시작하면 `processing`의 각 작업에 대해 DB 쿠폰이 있으면 ISSUED로 맞추고, 미발급이면 원래 접수번호로 되돌린다. DB 수량도 다시 읽는다. DB 커밋과 Redis 쓰기는 서로 다른 트랜잭션이며 분산 트랜잭션으로 묶이지 않는다.
- 발급/후속 배정 오류 후에는 새 신청이 워커를 다시 깨울 수 있다. DB 커밋 후 Redis 확정 실패처럼 결과가 불명확한 예약은 재시작 시 대조한다. 장애 복구 후 서버를 재시작하여 남은 작업을 재개한다. 무한 즉시 재시도로 장애를 확대하지 않는다.
- 이 복구는 **Redis 데이터가 남아 있다는 조건**이다. Redis 자체 데이터 유실까지 복구하는 접수 원장은 구현하지 않았다. Redis 영속성·복제·백업 설정은 운영 환경에서 따로 결정한다. 이미 DB에 발급된 쿠폰은 Redis 장애와 관계없이 DB에 남는다.
- 조회용 캐시 장애는 DB 조회로 대체한다. 무효화에 실패해도 이미 커밋된 발급/정산을 실패로 돌리지 않는다. 표시가 TTL 동안 늦을 수 있으나, 실제 사용 API는 항상 DB를 잠그고 검증한다. 회원 ACTIVE 여부도 캐시하지 않고 매번 확인하며, 만료 표시는 캐시 조회 시 다시 계산한다.

## 검증

기본 테스트: `gradlew.bat test`. 실제 Redis/PostgreSQL 통합 테스트는 일반 실행에서 건너뛰며, 테스트용 DB/Redis 환경 변수가 있을 때만 실행한다. `FreeCouponPostgresTest`는 `chagok_coupon_verify_*` 이름의 격리 DB만 허용한다.

- 동시 중복 신청, FIFO 예약, 총수량 초과 방지
- DB를 일부러 멈춰 놓은 동안 다른 접수·조회·취소·종료가 진행되는지 확인
- DB 실패 시 재예약, 취소/재참여, 과거 회차 작업 격리
- Redis 재시작 복구 시 미커밋 작업 재예약 및 이미 커밋된 작업의 중복 발급 방지
- 캐시 TTL, 무효화 뒤 늦은 캐시 저장 차단, 캐시 장애 대체
- 실제 DB 정산 후 USED 표시, 롤백 시 캐시 버전 유지, 복구 커밋 후 무효화
- 반복 쿠폰함 조회 시 쿠폰 조회 SQL이 생략되고 계정 상태 조회는 유지되는지 확인

기능 정확성과 SQL 조회 감소를 검증하는 테스트이며, 전체 발급 처리량이 증가했다는 부하 테스트 결과는 아니다.

실제 PostgreSQL + Redis 검증에서 쿠폰함 조회는 최초 2개 SQL(회원 상태 + 쿠폰 목록), 캐시 재조회는 1개 SQL(회원 상태)로 확인했다. 캐시가 있어도 휴면 계정은 403으로 차단한다.
