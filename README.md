<div align="center">

# 차곡 · CHAGOK

### 영상 분석과 실시간 알림을 결합한 주차장 통합 관리 시스템

입출차 기록과 주차 현황을 연결하는 **관리자 웹 · 고객 앱 서비스**

<img src="https://img.shields.io/badge/Java-21-437291?style=flat-square" alt="Java 21" />
<img src="https://img.shields.io/badge/Spring_Boot-4.2.0-6DB33F?style=flat-square&amp;logo=springboot&amp;logoColor=white" alt="Spring Boot 4.2.0" />
<img src="https://img.shields.io/badge/PostgreSQL-4169E1?style=flat-square&amp;logo=postgresql&amp;logoColor=white" alt="PostgreSQL" />
<img src="https://img.shields.io/badge/Python-3776AB?style=flat-square&amp;logo=python&amp;logoColor=white" alt="Python" />
<img src="https://img.shields.io/badge/FastAPI-009688?style=flat-square&amp;logo=fastapi&amp;logoColor=white" alt="FastAPI" />
<img src="https://img.shields.io/badge/ONNX-005CED?style=flat-square&amp;logo=onnx&amp;logoColor=white" alt="ONNX" />

[소개](#프로젝트-소개) · [기획 배경](#기획-배경과-문제-정의) · [주요 기능](#주요-기능) · [아키텍처](#서비스-아키텍처) · [기술 스택](#기술-스택) · [로컬 실행](#로컬-실행)

</div>

---

## 프로젝트 소개

**차곡(CHAGOK)**은 영상에서 차량·번호판·주차면을 분석하고 지점별 주차 정보와 연결하는 통합 관리 프로젝트입니다. 관리자는 웹에서 입출차·빈자리·확인 필요 기록을 관리하고, 고객은 앱에서 차량을 등록하고 주차 현황을 확인합니다.

> 이 저장소는 **Spring Boot 백엔드**입니다. React 관리자 웹, Flutter 고객 앱, Python FastAPI 분석 서버와 연동하며, 준비한 영상·이미지를 활용해 서비스 흐름을 시연합니다. 현재 개발 진행 중입니다.

## 기획 배경과 문제 정의

운전자는 빈자리와 전용 주차면의 이용 조건을 확인하기 위해 이동하고, 관리자는 영상과 입출차 내역을 반복해서 살펴야 합니다. 차곡은 이 정보를 연결해 **주차 탐색과 운영 관리의 불편을 줄이는 것**을 목표로 합니다.

| 문제 | 구현 방향 |
| --- | --- |
| 빈자리의 위치와 상태를 파악하기 어려움 | 지점·층·구역·주차면별 상태 관리와 빈자리 집계 |
| 영상과 차량 이용 이력이 분리되어 있음 | 번호판 분석 결과를 차량·입출차 기록과 연결 |
| 확인이 필요한 기록을 추적하기 어려움 | `NEEDS_CHECK` 목록·상태 변경 시각과 관리자 알림 관리 |
| 사용자와 지점마다 접근 범위가 다름 | JWT 역할과 회원 본인·등록 차량·관리자 소속 지점 검사 |

## 주요 기능

| 기능 | 내용 |
| --- | --- |
| **인증·회원 관리** | 회원가입, 회원·관리자 JWT 로그인, BCrypt 비밀번호 검증, 회원 상태 관리 |
| **주차장·차량 관리** | 지점·층·구역·주차면 관리, 인식 주차면 일괄 등록, 회원·차량 연결 |
| **영상 분석·입출차** | FastAPI 번호판 분석 요청, 차량 조회·생성, 입차 기록 생성 및 출차 처리 |
| **현황·대시보드** | 층별 점유·빈자리 집계, 기간별 입출차 수와 전용 주차면 목록 조회 |
| **확인 필요 기록** | 담당 지점의 `NEEDS_CHECK` 기록·위치·상태 변경 시각 조회 |
| **관리자 알림** | SSE 구독, 알림 저장·목록·읽음 처리, 테스트 알림 전송 |

## 서비스 아키텍처

```text
React 관리자 웹 / Flutter 고객 앱
              │ REST API · JWT
              ▼
       Spring Boot ◀── HTTP(RestClient) ──▶ FastAPI
              │                              └─ YOLO · OCR · ONNX
              ├─ JPA ──▶ PostgreSQL
              └─ 알림 저장 → 커밋 후 SSE → 관리자 웹
```

Java는 인증·권한·주차 업무와 저장을, Python은 영상 전처리·모델 추론·분석 API를 담당합니다. 분석 결과와 업무 알림의 전체 흐름은 통합을 진행하고 있습니다.

## 기술 스택

| 구분 | 기술 | 활용 |
| --- | --- | --- |
| **Java 백엔드** | Java 21, Spring Boot 4.2.0, Spring MVC, Gradle, Lombok | 주차 업무 REST API |
| **인증·데이터** | Spring Security, JWT(jjwt), BCrypt, Spring Data JPA, Hibernate | 인증·접근 권한 및 데이터 저장 |
| **통신·알림** | RestClient, SSE, Spring Scheduler | FastAPI 호출, 관리자 알림, 회원 정리 작업 |
| **Python AI** | PyTorch, Ultralytics YOLO, OpenCV, NumPy, EasyOCR | 객체 탐지·번호판 OCR·영상 처리 |
| **모델 서빙** | ONNX, ONNX Runtime, FastAPI, Pydantic, Uvicorn | 모델 추론과 분석 API |
| **클라이언트** | React, Vite, Axios, Flutter, Dart | 관리자 웹·고객 앱 |
| **DB·개발 환경** | PostgreSQL, Docker Desktop, Git·GitHub | 로컬 DB 실행과 협업 |

## 핵심 설계

- **위치와 이력 연결** · 지점 → 층 → 구역 → 주차면 구조와 회원·차량·주차 기록을 연결합니다.
- **상태 구분** · 사용 여부와 점유 상태를 분리하고, `UNKNOWN`은 빈자리로 집계하지 않습니다.
- **업무 처리 분리** · Python의 분석 결과를 Spring이 검증하고 주차 기록으로 반영합니다.
- **알림 정합성** · DB 커밋 후 SSE를 전송하고, 알림 이력과 읽음 상태를 저장합니다.

## 개발 현황과 계획

- **연동 확인** · 회원가입·JWT 로그인 및 React·Flutter 인증, 번호판 분석 결과의 입출차 저장
- **통합 진행** · 주차면·차량·주차 기록 상태 동기화, 업무 이벤트별 SSE 연결, 영상 시연 검증
- **확장 목표** · 차량 유형·회원 등급별 주차면 안내, AWS RDS 공용 DB 구성
- **도입 검토** · Redis, Flyway, Actuator·Micrometer·Prometheus·Grafana, k6

## 로컬 실행

<details>
<summary>개발 환경 · JWT 설정 · 실행 방법</summary>

JDK 21과 PostgreSQL을 준비하고 DB `chagok`을 생성합니다. [application.properties](src/main/resources/application.properties)의 DB 접속 정보를 로컬 환경에 맞춥니다.

프로젝트 루트에 `.env`를 만들고 다음 값을 설정합니다. 현재 Spring 설정이 이 파일을 읽습니다.

```properties
JWT_SECRET=Base64로_인코딩한_32바이트_이상의_비밀키
JWT_EXPIRATION_MS=3600000
```

키가 없다면 PowerShell에서 생성한 값을 사용합니다.

```powershell
$jwtBytes = New-Object byte[] 32
$jwtRng = [Security.Cryptography.RandomNumberGenerator]::Create()
$jwtRng.GetBytes($jwtBytes)
$jwtRng.Dispose()
[Convert]::ToBase64String($jwtBytes)
```

`.env`는 값에 따옴표를 붙이지 않고 UTF-8(BOM 없음)으로 저장합니다. Git에서 제외하고 비밀키를 공유하지 않습니다. 배포 환경에서는 서버 환경변수 등으로 주입합니다.

```powershell
git check-ignore -v .env
.\gradlew.bat bootRun
```

- Spring 기본 포트는 `8080`이며 `JWT_SECRET`이 없으면 시작되지 않습니다.
- 영상 분석은 모델 파일과 FastAPI 서버가 필요합니다. `PLATE_API_BASE_URL`의 기본값은 `http://127.0.0.1:8000`입니다.
- 현재 `ddl-auto=update`, `spring.sql.init.mode=never`입니다. 테이블 생성 후 [샘플 SQL](src/main/resources/sql/chagok_sample.sql)을 **빈 개발용 DB에 한 번 실행**합니다. SQL 파일을 수정해도 기존 데이터가 자동으로 바뀌지는 않습니다.

</details>

## 상세 문서

- [확인 필요·위반 주차 목록의 API와 화면 연동 범위](docs/violation-records.md)
- [개발용 샘플 데이터](src/main/resources/sql/chagok_sample.sql)
- [애플리케이션 설정](src/main/resources/application.properties)
