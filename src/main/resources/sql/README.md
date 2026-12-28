# 차곡 SQL 안내

일반적으로는 **전체 구조 생성**과 **데모 데이터 입력** 두 파일만 사용합니다.
기존 RDS 데이터를 유지하며 구조를 보완하는 경우만 업그레이드 파일을 사용합니다.

| 파일 | 대상 | 역할 |
|---|---|---|
| [chagok_schema.sql](chagok_schema.sql) | 새 빈 PostgreSQL DB | 전체 34개 테이블 / 362개 컬럼, 시퀀스·PK·FK·CHECK·인덱스 생성. 데이터 입력 없음 |
| [chagok_sample.sql](chagok_sample.sql) | 구조를 만든 빈 개발·시연 DB | 기존 데모 계정·지점·주차·결제 데이터와 AI 보고서 운영 규정 6개 입력 |
| [chagok_upgrade.sql](chagok_upgrade.sql) | 기존 업무 테이블이 있는 RDS | 기존 데이터 유지, 추가 기능·쿠폰·결제 할인·푸시·레이아웃·챗봇 구조 보완 |

## 새 DB / 시연 DB

DB를 만들고 연결한 뒤 아래 순서로 실행합니다.

```bash
psql -h RDS주소 -U 계정 -d DB이름 -v ON_ERROR_STOP=1 -f chagok_schema.sql
psql -h RDS주소 -U 계정 -d DB이름 -v ON_ERROR_STOP=1 -f chagok_sample.sql
```

`pgvector`를 생성할 수 있는 계정과 해당 확장을 지원하는 PostgreSQL이 필요합니다.
샘플은 빈 DB에서 한 번 실행하는 용도입니다. 자동 TRUNCATE/삭제는 하지 않습니다.
기존 데모 계정과 주차·결제 생성 기간은 유지했고, 결제 샘플에는 할인 전 금액과 할인액도 입력합니다.
쿠폰 이벤트/회원 쿠폰, 분석 작업, 출차 작업, 푸시 이력 등은 해당 기능 사용 시 생성되므로 처음에는 비어 있습니다.
기존 `COPY FROM stdin` 규정 데이터는 일반 INSERT로 바꾸어 `psql` 전용 입력 구문을 없앴습니다.

## 기존 RDS

RDS 스냅샷/덤프를 보관한 뒤 **chagok_upgrade.sql만** 실행합니다.
생성용과 데모용 SQL을 기존 RDS에 이어서 실행하지 않습니다.

```bash
psql -h RDS주소 -U 계정 -d chagok -v ON_ERROR_STOP=1 -f chagok_upgrade.sql
```

- 기존 02 업그레이드, 추가 테이블, 쿠폰 업그레이드 내용을 하나로 합쳤습니다.
- 회원·차량·주차기록·결제 행을 지우거나 샘플 데이터로 덮어쓰지 않습니다.
- 구역 좌표는 `wook_zone_layout_v2`를 유지하며 `parking_zone_layout`에 없는 구역만 복사합니다.
- `payment.original_amount`가 NULL인 기존 결제만 `amount`로 보완합니다.
- `report_rules` 내용은 변경하지 않습니다. 운영 규정 최초 등록은 [배포 전달 자료](배포-전달자료.md)를 참고하세요.
- 한 트랜잭션이므로 실패하면 이 파일의 변경은 롤백됩니다. 데이터가 새 제약조건을 위반하면 원인을 먼저 해결해야 합니다.
- 기존 기본 업무 테이블을 전제로 한 추가 업그레이드이며, 임의로 변경한 과거 DB 구조를 자동 추측/복구하지 않습니다.

## 전체 테이블 목록

기존 SQL에만 있는 확장/이력 테이블도 삭제하지 않고 전체 구조에 보존했습니다.
현재 이름은 `parking_zone_layout`이며, 기존 `wook_zone_layout_v2`와 다른 기존 `wook_*` 테이블도 유지했습니다.

| 테이블 | 컬럼 수 |
|---|---:|
| `admin` | 8 |
| `branch` | 8 |
| `checkpoint_blobs` | 6 |
| `checkpoint_migrations` | 1 |
| `checkpoint_writes` | 9 |
| `checkpoints` | 7 |
| `coupon_event` | 5 |
| `fee_policy` | 10 |
| `member` | 8 |
| `member_coupon` | 9 |
| `notification` | 9 |
| `parking_floor` | 8 |
| `parking_record` | 11 |
| `parking_seat` | 9 |
| `parking_zone` | 6 |
| `parking_zone_layout` | 5 |
| `payment` | 18 |
| `push_installation` | 5 |
| `push_send_log` | 13 |
| `rag_chunks` | 4 |
| `register` | 8 |
| `report_rules` | 4 |
| `vehicle` | 6 |
| `wook_analysis_result_v2` | 22 |
| `wook_analysis_video_export` | 17 |
| `wook_exit_apply_log` | 31 |
| `wook_exit_session` | 25 |
| `wook_notice_delivery` | 11 |
| `wook_notice_recipient_set` | 10 |
| `wook_notice_send_job` | 18 |
| `wook_parking_audit` | 22 |
| `wook_parking_idempotency` | 7 |
| `wook_seat_photo_analysis` | 16 |
| `wook_zone_layout_v2` | 6 |
| **합계** | **362** |

## 자동 실행과 확인 범위

현재 `application.properties`의 `spring.sql.init.mode=never` 설정은 변경하지 않았습니다.
폴더에 넣거나 CD를 실행하는 것만으로 SQL이 자동 적용되지는 않습니다.
샘플 경로 `classpath:sql/chagok_sample.sql`도 그대로 유지됩니다.

정리 전 SQL 전체의 테이블·컬럼 합집합과 현재 Spring 엔티티 18개의 컬럼을 정적으로 대조했습니다.
외래키 대상, 샘플 INSERT 컬럼, 중복 인덱스 이름도 확인했습니다. 실제 DB 실행/배포 테스트는 하지 않았습니다.
사용자가 추가한 챗봇 5개 테이블을 생성용·기존 DB 업그레이드 SQL에 포함했습니다. Python이 연결하는 DB(`CHATBOT_DB_NAME`)에 적용해야 하며, 파일 저장이나 CD 실행만으로 운영 RDS에 반영되지 않습니다.
기존 테이블과 행은 삭제하지 않고 `checkpoint_migrations`의 버전도 수동 입력하지 않습니다. 배포된 LangGraph의 `PostgresSaver.setup()`이 필요한 후속 마이그레이션과 인덱스를 관리합니다.
`rag_chunks` 테이블 생성과 문서·임베딩 데이터 등록은 별도입니다. 이 SQL은 로컬 `mydb`의 문서나 대화 이력을 복사하지 않습니다.
실제 RDS에만 수작업으로 추가한 다른 구조는 이 목록의 보장 범위가 아닙니다.
