<div align="center">

# 차곡 · CHAGOK

### 영상 분석과 실시간 알림을 결합한 주차장 통합 관리 시스템

차량의 입차부터 주차 현황 확인과 출차 기록까지 연결하는 **관리자 웹 · 고객 앱 서비스**

<img src="https://img.shields.io/badge/Java-21-437291?style=flat-square" alt="Java 21" />
<img src="https://img.shields.io/badge/Spring_Boot-4.2.0-6DB33F?style=flat-square&amp;logo=springboot&amp;logoColor=white" alt="Spring Boot 4.2.0" />
<img src="https://img.shields.io/badge/PostgreSQL-4169E1?style=flat-square&amp;logo=postgresql&amp;logoColor=white" alt="PostgreSQL" />
<img src="https://img.shields.io/badge/Python-3776AB?style=flat-square&amp;logo=python&amp;logoColor=white" alt="Python" />
<img src="https://img.shields.io/badge/FastAPI-009688?style=flat-square&amp;logo=fastapi&amp;logoColor=white" alt="FastAPI" />
<img src="https://img.shields.io/badge/ONNX-005CED?style=flat-square&amp;logo=onnx&amp;logoColor=white" alt="ONNX" />

[프로젝트 소개](#프로젝트-소개) · [기획 배경과 문제 정의](#기획-배경과-문제-정의) · [주요 기능](#주요-기능) · [서비스 아키텍처](#서비스-아키텍처) · [기술 스택](#기술-스택) · [핵심 설계](#핵심-설계) · [로컬 실행](#로컬-실행)

</div>

---

## 프로젝트 소개

**차곡(CHAGOK)**은 주차장 영상에서 차량·번호판·주차면을 분석하고, 그 결과를 지점별 주차 데이터와 연결하는 주차장 통합 관리 프로젝트입니다.

관리자는 웹에서 **층·구역별 주차 현황, 입출차 기록, 확인이 필요한 주차 기록과 알림**을 확인합니다. 고객은 앱에서 회원가입과 차량 등록을 진행하고, 주차 현황과 본인 차량 정보를 확인하는 흐름을 이용합니다. 차량 유형과 회원 등급을 고려한 주차면 안내를 확장 목표로 두고 있습니다.

현재는 준비한 영상·이미지를 입력해 분석 결과와 업무 처리 흐름을 시연하는 방식으로 개발하고 있습니다. Python에서 모델 학습·추론과 FastAPI 서빙을, Java에서 인증·권한·데이터 저장·주차 업무 API를 담당합니다.

> 이 저장소는 차곡의 **Spring Boot 백엔드**입니다. React 관리자 웹, Flutter 고객 앱, Python FastAPI 분석 서버와 연동합니다. 프로젝트는 개발 진행 중이며, 현재 구현 범위와 확장 계획을 구분해 정리했습니다.

## 기획 배경과 문제 정의

대형 주차장에서 운전자는 빈자리를 찾기 위해 여러 층과 구역을 이동합니다. 자리가 보여도 전기차·장애인·VIP 전용 등 이용 조건을 확인해야 합니다. 관리자는 영상, 입출차 내역, 주차면 상태를 함께 살펴야 하지만 정보가 분리되어 있으면 현황 파악과 확인이 필요한 차량의 대응이 늦어질 수 있습니다.

차곡은 **영상에서 얻은 정보를 실제 주차 업무에 연결하고, 운전자와 관리자가 같은 주차 현황을 활용할 수 있도록 하는 것**을 목표로 기획했습니다.

| 해결하고자 하는 문제 | 서비스 구현 방향 |
| --- | --- |
| 빈자리의 위치와 이용 가능 여부를 한 번에 파악하기 어려움 | 지점 → 층 → 구역 → 주차면 구조로 위치와 점유 상태를 관리하고 빈자리 집계 제공 |
| 차량의 입차·출차 정보와 주차 위치가 분리되어 있음 | 차량·주차면·지점을 주차 기록으로 연결하고, 번호판 분석 결과를 입출차 처리에 활용 |
| 영상만으로는 확인이 필요한 차량과 기록을 추적하기 어려움 | `NEEDS_CHECK` 상태와 상태 변경 시각을 관리하고 담당 지점 관리자에게 목록 제공 |
| 화면을 수동으로 새로고침해야 새 알림을 확인할 수 있음 | 알림 저장·읽음 처리와 SSE 전송 기능을 구성하고 업무 이벤트 연동 확대 |
| 회원·관리자 또는 지점 간 데이터 접근 범위를 구분해야 함 | JWT 역할 기반 인증과 서비스의 회원 본인·차량 등록 관계·관리자 소속 지점 검사 적용 |
| 실제 설비가 준비되기 전에도 통합 흐름을 검증해야 함 | 영상·이미지 입력, 분석 API, 주차 기록 저장, 웹·앱 조회를 연결하는 시연 환경 구성 |

## 주요 기능

| 기능 | 현재 구현 내용 |
| --- | --- |
| **회원·관리자 인증** | 회원가입, 회원·관리자 로그인, BCrypt 비밀번호 검증, JWT 발급·인증, 회원 상태 검사 |
| **주차장 구조 관리** | 지점·층·구역·주차면 등록·조회·수정, 주차면 유형 및 사용 여부 관리 |
| **인식 주차면 등록** | 분석된 주차면 번호를 층·구역과 연결해 일괄 저장하고 기존 등록 면과의 중복 확인 |
| **차량·회원 연결** | 차량 정보 등록, 회원과 차량의 등록 관계 관리, 등록 관계에 따른 조회·수정 권한 확인 |
| **번호판 분석·입출차** | 영상을 FastAPI에 전달하고, 번호판 분석 결과로 차량 조회·생성 및 입차·출차 기록 처리 |
| **현황·대시보드** | 지점과 층별 점유·빈자리·미확인 상태 집계, 기간별 입출차 수 및 전용 주차면 목록 조회 |
| **확인 필요 기록** | 관리자 소속 지점의 `NEEDS_CHECK` 기록, 위치 정보, 상태 변경 시각 조회 및 상태 변경 |
| **관리자 알림** | SSE 구독, 지점 관리자별 알림 저장·목록 조회·읽음 처리, 테스트 알림 전송 |
| **회원 상태 관리** | 회원 상태 변경 및 설정된 보관 기간이 지난 탈퇴 회원의 주기적 정리 |

회원가입·로그인은 React·Flutter 연동을 확인했으며, 영상 분석 API와 주차 데이터 처리, SSE 업무 알림의 전체 흐름은 통합을 진행하고 있습니다. 확인 필요 기록의 화면 연동 범위는 [상세 문서](docs/violation-records.md)에 정리했습니다.

### 입출차 처리 흐름

```text
관리자 영상 업로드
    ↓
Spring: 인증·파일 검증 → FastAPI에 번호판 분석 요청
    ↓
FastAPI: 영상 처리 → 차량·번호판 탐지 → OCR → 분석 결과 반환
    ↓
Spring: 관리자 지점과 분석된 번호판을 기준으로 업무 처리
    ├─ 입차: 차량 조회·생성 → 미출차 기록 확인 → 입차 기록 생성
    ├─ 출차: 기존 미출차 기록 조회 → 출차 시각·EXITED 상태 반영
    └─ 판독 불가·확인 필요: 처리 결과 또는 NEEDS_CHECK 상태로 구분
    ↓
PostgreSQL 저장 → 주차 기록·대시보드 조회에 반영
```

## 서비스 아키텍처

```text
React 관리자 웹 / Flutter 고객 앱
            │
            │ HTTP REST API · JWT
            ▼
      Java · Spring Boot ── RestClient ──▶ Python · FastAPI
            │                             │
            │                             └─ OpenCV · YOLO · OCR · ONNX 추론
            │          ◀── 분석 결과 ──────┘
            │
            ├─ Spring Data JPA ──▶ PostgreSQL
            │
            └─ 관리자 알림 저장 → 커밋 후 SSE 전송 → 관리자 웹
```

- **Spring Boot**는 인증·인가, 주차장 구조, 회원·차량 관계, 주차 기록과 알림 데이터를 관리합니다.
- **FastAPI**는 이미지·영상 전처리와 모델 추론을 수행하고 분석 결과를 API로 반환합니다.
- **PostgreSQL**은 사전에 등록한 주차장 정보와 운영 중 갱신되는 주차 기록·알림을 저장합니다.
- **SSE**는 관리자 알림을 전달하는 기반이며, 분석 결과와 업무 상태 변경에 대한 자동 알림 연결을 확대하고 있습니다.
- **Docker Desktop**은 로컬 PostgreSQL 실행에 사용합니다. 공동 개발·운영 DB는 AWS RDS로 구성할 계획입니다.

## 기술 스택

### Java 백엔드 · 이 저장소

| 구분 | 기술 | 활용 |
| --- | --- | --- |
| 언어·프레임워크 | Java 21, Spring Boot 4.2.0, Spring MVC | 주차 업무 REST API와 요청·응답 처리 |
| 데이터 저장 | PostgreSQL, Spring Data JPA, Hibernate | 엔티티 관계, 주차 기록 저장, 지점·기간별 현황 집계 |
| 인증·인가 | Spring Security, JWT(jjwt), BCrypt | 무상태 인증, 회원·관리자 역할 및 데이터 접근 범위 검사 |
| 외부 API 통신 | RestClient, JDK HttpClient | FastAPI 호출, 영상 업로드 전달, 연결·응답 시간 제한과 오류 처리 |
| 실시간 알림 | SSE, SseEmitter | 관리자별 구독 연결과 알림 전송 |
| 업무 처리·주기 실행 | `@Transactional`, Spring Scheduler | 변경 작업의 원자성, 커밋 후 알림 전송, 탈퇴 회원 정리 |
| 빌드·보조 도구 | Gradle, Lombok | 의존성 관리·빌드, 반복 코드 축소 |

### Python AI·API 서버 · 연계 프로젝트

| 구분 | 기술 | 활용 |
| --- | --- | --- |
| 모델 학습·객체 탐지 | Python, PyTorch, Ultralytics YOLO | 차량·번호판·주차면 탐지 모델 학습 및 추론 |
| 이미지·영상·문자 처리 | OpenCV, NumPy, EasyOCR, OCR 모델 | 프레임 전처리, 번호판 영역 처리, 문자 인식 및 결과 보정 |
| 모델 배포·실행 | ONNX, ONNX Runtime | 학습 모델 변환과 추론 실행 |
| API 서빙 | FastAPI, Pydantic, Uvicorn | 이미지·영상 분석 API와 요청·응답 데이터 검증 |

### 클라이언트 · 개발 환경

| 구분 | 기술 | 활용 |
| --- | --- | --- |
| 관리자 웹 | React, JavaScript, Vite, React Router, Axios | 관리자 화면, 화면 이동, JWT 기반 API 연동 |
| 고객 앱 | Flutter, Dart, HTTP | 회원가입·로그인, 차량 등록 및 고객용 주차 화면 |
| 로컬 DB·협업 | Docker Desktop, Git·GitHub | PostgreSQL 실행, 소스 코드 버전 관리와 팀 협업 |

### 도입 검토 · 운영 확장 계획

아래 항목은 현재 운영에 적용한 기술과 구분한 **확장 후보 및 계획**입니다.

| 기술 | 적용 목적 |
| --- | --- |
| AWS RDS | 팀원과 서비스가 공통으로 사용하는 PostgreSQL 환경 구성 |
| Flyway | DB 구조 변경을 버전 SQL로 관리하고 팀·배포 환경에 일관되게 반영 |
| Redis | JWT 폐기 정보와 만료 시간 관리, 필요한 조회 데이터 캐시 |
| Actuator·Micrometer·Prometheus·Grafana | API 지연·오류, JVM·DB 연결 풀 상태 수집 및 시각화 |
| k6 | 로그인·조회 API의 부하 테스트와 성능 개선 전후 비교 |

## 핵심 설계

**1. 주차장 위치 구조와 차량 이용 이력의 연결**

지점·층·구역·주차면을 계층으로 구성하고, 차량·지점·주차면·입출차 시각을 주차 기록으로 연결합니다. 회원과 차량은 별도 등록 관계로 관리하며, 입차 직후처럼 위치를 아직 모르는 기록은 주차면 없이 저장할 수 있습니다.

**2. 운영 여부와 점유 상태의 분리**

주차면의 사용 가능 여부와 `EMPTY`·`OCCUPIED`·`UNKNOWN` 점유 상태를 구분합니다. 빈자리 집계는 운영 중인 지점의 활성 층·구역·주차면 중 `EMPTY`인 면을 대상으로 하며, 탐지되지 않은 `UNKNOWN`을 빈자리로 계산하지 않습니다.

**3. 모델 추론과 주차 업무 처리의 분리**

Python은 분석 결과를 반환하고, Spring이 관리자 지점·등록 차량·기존 주차 기록을 확인해 업무 데이터를 저장합니다. 번호판 분석 결과와 처리 결과를 함께 반환하며, 파일 오류·모델 사용 불가·연결 실패·응답 지연을 구분해 클라이언트에 전달합니다.

**4. 로그인 역할과 데이터 접근 범위의 구분**

Spring Security에서 URL별 인증·역할 정책을 적용하고, 서비스에서 회원 본인 여부, 차량 등록 관계와 관리자 소속 지점을 확인합니다. 로그인 상태만으로 다른 회원이나 지점의 데이터를 다루지 않도록 접근 범위를 검사합니다.

**5. DB 저장이 확정된 이후의 알림 전송**

알림을 DB에 저장하고 트랜잭션 커밋 이후에 SSE로 전달합니다. 저장 실패 시 화면에만 알림이 표시되는 상황을 줄이고, 알림 목록과 읽음 상태를 별도로 조회할 수 있도록 구성했습니다.

## 로컬 실행

### 1. 실행 환경 준비

- JDK 21과 PostgreSQL을 준비합니다. PostgreSQL은 Docker Desktop 컨테이너로 실행할 수 있습니다.
- 프로젝트 DB `chagok`을 생성하고, [application.properties](src/main/resources/application.properties)의 DB 주소·계정·비밀번호를 로컬 환경에 맞춥니다. 현재 기본 접속 주소는 `localhost:5432/chagok`입니다.
- 영상 분석을 사용할 때는 모델 파일이 준비된 Python FastAPI 서버를 실행합니다. 번호판 API 주소는 `PLATE_API_BASE_URL`로 지정하며 기본값은 `http://127.0.0.1:8000`입니다.

### 2. JWT 비밀키 설정

프로젝트 루트(`build.gradle`이 있는 폴더)에 `.env`를 만듭니다. 현재 설정은 `spring.config.import=optional:file:.env[.properties]`를 통해 이 파일을 읽습니다.

```properties
JWT_SECRET=Base64로_인코딩한_32바이트_이상의_비밀키
JWT_EXPIRATION_MS=3600000
```

로컬 키가 아직 없다면 PowerShell에서 다음 명령으로 생성할 수 있습니다.

```powershell
$jwtBytes = New-Object byte[] 32
$jwtRng = [Security.Cryptography.RandomNumberGenerator]::Create()
$jwtRng.GetBytes($jwtBytes)
$jwtRng.Dispose()
[Convert]::ToBase64String($jwtBytes)
```

출력한 값을 `JWT_SECRET`에 넣습니다. `.env`는 Java properties 형식으로 읽으므로 값에 따옴표를 붙이지 않고, UTF-8(BOM 없음)으로 저장합니다. 개발자마다 독립된 로컬 서버를 사용한다면 서로 다른 키를 사용할 수 있습니다.

`.env`가 Git 추적에서 제외되는지도 확인합니다.

```powershell
git check-ignore -v .env
```

비밀키는 저장소·이슈·메신저에 공유하지 않습니다. 키가 바뀌면 기존 토큰을 검증할 수 없으므로 다시 로그인해야 합니다. 배포 환경에서는 서버의 환경변수나 비밀값 관리 기능으로 주입합니다.

### 3. Spring 실행 및 샘플 입력

프로젝트 루트에서 실행합니다.

```powershell
.\gradlew.bat bootRun
```

기본 포트는 `8080`입니다. 로컬 기본 설정은 다음과 같습니다.

```properties
spring.jpa.hibernate.ddl-auto=update
spring.sql.init.mode=never
```

JPA 엔티티를 기준으로 테이블 구조를 생성·갱신하며, [샘플 SQL](src/main/resources/sql/chagok_sample.sql)은 자동으로 실행하지 않습니다. 샘플이 필요한 경우 테이블 생성 이후 **빈 개발용 DB에서 한 번 실행**합니다. 샘플 파일을 수정해도 이미 저장된 데이터가 자동으로 바뀌지는 않습니다.

### 주요 선택 설정

| 키 | 기본값 | 설명 |
| --- | --- | --- |
| `JWT_SECRET` | 필수 | Base64 형식의 JWT 서명 키 |
| `JWT_EXPIRATION_MS` | `3600000` | 토큰 유효 시간, 밀리초 단위 |
| `PLATE_API_BASE_URL` | `http://127.0.0.1:8000` | 번호판 분석 FastAPI 서버 주소 |
| `PLATE_VIDEO_MAX_FILE_SIZE` | `50MB` | 영상 업로드 파일 크기 제한 |
| `PLATE_VIDEO_MAX_REQUEST_SIZE` | `51MB` | 업로드 요청 전체 크기 제한 |

`JWT_SECRET`이 없으면 Spring이 시작되지 않습니다. 영상 분석 API는 Python 서버와 해당 모델 파일이 준비되어 있어야 동작합니다.

## 개발 현황과 다음 단계

- **기반 구현** · JWT 인증과 회원·차량·주차장 관리 API, PostgreSQL 저장, 대시보드 집계, SSE 알림 저장·구독·읽음 처리
- **연동 확인·확장** · React·Flutter 인증, 번호판 분석 결과의 입출차 저장, 인식 주차면 등록, 확인 필요 기록의 관리자 화면 조회
- **통합 진행** · 영상 분석에 따른 주차면·차량·주차 기록의 상태 동기화, 업무 이벤트별 SSE 알림 연결, 반복 영상 시연 검증
- **서비스 확장 목표** · 차량 유형·회원 등급을 고려한 주차면 안내, 공용 DB 운영, 변경 이력·성능 측정 체계 마련

## 상세 문서

- [확인 필요·위반 주차 목록의 API와 화면 연동 범위](docs/violation-records.md)
- [개발용 샘플 데이터](src/main/resources/sql/chagok_sample.sql)
- [애플리케이션 설정](src/main/resources/application.properties)
