# 무료주차쿠폰

- 정산 시점의 남은 요금 전액 할인, 정산당 1장, 발급 시각부터 7일(168시간), 전 지점 공통.
- 기본 회원 할인 후 적용. 기존 출차 유예시간 경과 후에는 추가 요금이 생깁니다. 하루 종일 무료권은 아닙니다.
- 발급 완료는 PostgreSQL 커밋 후 SSE로 통지. 이벤트당 회원 1장 유일 제약 및 이벤트 행 잠금.
- GET /api/event/coupons: 내 발급/사용/만료 쿠폰함.
- POST /post_paymentReady: {recordId, memberCouponId?}. 쿠폰 적용 시 settled=true, amount=0. PG 창 호출 금지.
- 쿠폰 사용/0원 DONE 정산을 하나의 DB 트랜잭션으로 확정. 반복 요청은 동일 완료 응답. 무료 요금에는 쿠폰 소비 안 함.
- 기존 payment.amount는 실결제액, discount_amount는 할인액. 재조회/출차 때 할인 크레딧도 차감.
- 관리자 0원 정산 취소는 PG 없이 쿠폰 복원(만료일 연장 없음), 정산 상태 재계산.
- 대기열은 여전히 메모리. 발급 완료 쿠폰/이벤트/결제는 DB, 미발급 신청의 장애 복구는 미지원.

## DB 적용
현재 ddl-auto=update이면 Spring 재시작 시 새 테이블/열을 추가합니다. 운영처럼 기존 테이블 변경을 직접 관리하면 src/main/resources/sql/chagok_coupon_upgrade.sql을 PostgreSQL에서 한 번 실행한 뒤 배포하세요. 데이터 삭제는 없습니다. 기존 TEST 쿠폰은 영속 이력이 없어 자동 이전하지 않습니다. 새 이벤트를 시작해 새 쿠폰을 발급하세요.


## Python 연동
- `main_project_python/Service/payment_summary.py`에서 Spring의 DONE 정산을 집계합니다.
- `amount`는 실매출, `discountAmount`는 매출에 포함하지 않는 쿠폰 할인액입니다. `memberCouponId`가 있는 0원 DONE은 정상 완료 건수에 포함합니다.
- 관리자 챗봇의 일별·기간별·주간 통계가 할인액과 쿠폰 정산 건수를 따로 표시합니다. 취소된 쿠폰 정산은 할인 집계에서 제외합니다.
- Python은 쿠폰 발급·사용·요금 확정을 수행하지 않습니다. 그 처리는 인증된 Spring 서비스의 DB 트랜잭션이 담당합니다.

## 로컬 확인 순서
1. PostgreSQL을 실행하고 Spring을 재시작합니다. ddl-auto=update 또는 추가 SQL로 새 테이블/열을 생성합니다.
2. React 설정 메뉴에서 새 무료쿠폰 이벤트를 시작합니다. 과거 TEST 번호는 실제 DB 쿠폰으로 자동 이전하지 않습니다.
3. 회원 앱에서 이벤트 신청 후 '주차 정산 > 내 쿠폰함'을 확인합니다.
4. 요금이 있는 차량에서 쿠폰 1장을 선택하고 '0원 정산'을 확인합니다. Spring의 settled=true 응답이면 결제위젯을 열지 않습니다.
5. 쿠폰은 USED, payment는 DONE/amount=0/discountAmount=할인 전 남은 요금이 됩니다. 새 조회·출차에서도 같은 할인액을 반영합니다.
6. 쿠폰 미선택 시 기존 유료 결제 흐름입니다. 원래 0원인 차량에는 쿠폰을 소비하지 않습니다.

## 자동 검증
- 기본 Java 테스트: `gradlew.bat test` (DB가 필요한 테스트는 기본 건너뜀).
- 실제 PostgreSQL 테스트: `FreeCouponPostgresTest`는 COUPON_TEST_DB_URL이 chagok_coupon_verify_로 시작하는 별도 DB를 가리킬 때만 실행합니다. 발급/워커/쿠폰함/동시 사용/0원 정산/실패 롤백/유예 후 추가 요금을 검증합니다.
- Flutter: `flutter test test/free_coupon_payment_test.dart`.
- Python: `python -m unittest discover -s tests -p "test_coupon_payment_summary.py" -v` 및 기존 기간별 통계 테스트.
