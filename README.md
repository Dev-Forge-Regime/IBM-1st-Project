# UniPlace

> 방 찾기, 투어 예약, 계약, 월 청구·결제, 룸서비스, 입주 후 민원까지 코리빙(공유주거) 운영을 한곳에서 처리하는 웹 서비스.

**푸는 문제.** 코리빙은 방 탐색·방문 예약·계약·월 납부·공용공간 예약·민원이 서로 다른 채널(전화, 메신저, 엑셀)에 흩어지기 쉽다. UniPlace는 입주자용 화면과 운영자용 관리 화면을 한 시스템에 묶고, 운영 문의는 챗봇(AI 서비스)이 보조한다.

- 팀 프로젝트: 설진웅, 이주용, 이정빈, 황현지
- v1: 2026.01.13 ~ 2026.03.31
- v2: -
- 이 브랜치(`docs/review-guide`)는 코드를 바꾸지 않고 **리뷰용 문서와 화면 캡처만** 담는다.

---

## 최신 변경 확인

[본체 #90](https://github.com/Dev-Forge-Regime/IBM-1st-Project/pull/90)과 [AI #19](https://github.com/Dev-Forge-Regime/uniplace-ai/pull/19)를 함께 검증했다. 아래 항목은 합성 계정과 로컬 데이터로 재현할 수 있다.

- **민원 답변** · 관리자가 선택한 처리상태와 답변을 함께 저장한다. 응답이 끊겨 같은 답변을 다시 보내도 이용자 알림은 한 건이다. 다른 담당자의 변경과 충돌하면 작성 중인 초안을 보존하고 최신 답변을 확인할 수 있다. [화면 검사](uni-place-frontend/src/features/support/pages/ComplainDetail.test.jsx)
- **결제 준비** · 응답이 끊기거나 사용할 결제 주소가 없으면 장바구니를 유지하고 주문 상세로 안내한다. 월세 화면에서는 결제 상태를 새로고친 뒤 청구 항목을 다시 선택한다. [주문 검사](uni-place-frontend/src/features/commerce/pages/Checkout.test.jsx) · [월세 검사](uni-place-frontend/src/features/billing/pages/MyMonthlyCharges.test.jsx)
- **결제 오류** · 결제사 오류 본문과 승인 키를 로그나 챗봇에 전달하지 않는다. 승인 여부가 불확실하면 주문 상세나 월세 청구 내역에서 상태를 먼저 확인한다. [합성 결제사 검사](uni-place-backend/src/test/java/org/myweb/uniplace/domain/payment/application/PaymentErrorPrivacyTest.java)
- **민원 알림** · 접수 내용이 저장된 뒤 활성 관리자에게만 알린다. 일부 알림이 저장되지 않으면 모두 취소하고 재시도한다. 일반 문의를 긴급 신고로 수정하면 한 번 더 알린다. [MySQL 검사](uni-place-backend/src/test/java/org/myweb/uniplace/domain/support/application/ComplaintDeliveryMySqlTest.java) · [V34 적용과 복구 절차](uni-place-backend/scripts/COMPLAINT_DELIVERY.md)
- **문의 사진과 알림** · 1:1 문의 알림에 작성자 정보가 표시되지 않는다. 글 작성자와 현재 관리자만 사진을 열 수 있다. 사진 업로드가 실패해도 작성한 글은 하나만 남는다. [권한 검사](uni-place-backend/src/test/java/org/myweb/uniplace/domain/support/SupportPrivacyMySqlTest.java)
- **결제와 재고** · 주문 생성 응답이 끊겨도 같은 주문을 다시 확인할 수 있다. 미결제 주문을 취소하면 재고가 복구된다. 월 청구에서 납부액이 0원인 항목은 결제 대상에서 빠진다. [브라우저 시나리오](uni-place-frontend/e2e/booking-conflict.spec.js)
- **리뷰** · 실제 입주한 방을 선택해 리뷰를 작성하거나, 이미 작성한 리뷰를 바로 열 수 있다. [화면 코드](uni-place-frontend/src/features/review)
- **서비스 연동** · Spring이 보낸 JSON을 FastAPI가 처리하고 그 결과를 Spring이 다시 읽는다. 민원 긴급도 분류를 포함해 호환 모드별로 19건을 검사했다. [API 계약 검사](uni-place-backend/src/test/java/org/myweb/uniplace/domain/ai/application/gateway/AiWireContractTest.java)

## 1. 실행 화면

로컬에서 직접 띄워 찍은 화면이다(1440×900, 해상도 2배). 데이터는 Flyway가 넣는 데모 자료다.
데모 자료의 방 사진은 외부 이미지(Unsplash) 주소라 인터넷이 되는 환경에서는 보이고, 아래 스크린샷에서는 자리표시로 보인다.

| | |
|---|---|
| ![로그인](docs/review/images/01-login.png) | ![방 찾기](docs/review/images/02-rooms.png) |
| **로그인** — 이메일 로그인, 카카오·Google 소셜 로그인, 얼굴 인식 로그인 진입점. | **방 찾기** — 건물·방 유형·상태 필터와 방 목록(데모 데이터 165개 방). |
| ![방 상세](docs/review/images/03-room-detail.png) | ![룸서비스](docs/review/images/04-room-service.png) |
| **방 상세** — 월세·보증금·관리비, 면적·층·방향, 포함 옵션. | **룸서비스 주문(입주자)** — 건물별 상품 목록과 수량 담기. |
| ![관리자 대시보드](docs/review/images/05-admin-dashboard.png) | ![관리자 시설 관리](docs/review/images/06-admin-property.png) |
| **관리자 대시보드** — 오늘의 KPI, 매출 추이, 방 입주율. | **관리자 시설 관리** — 건물별 방 현황과 방 목록 필터·등록. |
| ![관리자 결제 관리](docs/review/images/07-admin-payments.png) | ![관리자 민원 접수](docs/review/images/08-admin-complaints.png) |
| **관리자 결제 관리** — 매출 트렌드, 결제·환불·정산 탭. | **관리자 민원 접수** — 유형·상태별 민원 목록. |

이 화면에 없는 기능(마이페이지, 공용공간·투어 예약, 계약 신청, 커뮤니티, 챗봇)은 아래 "주요 기능"에 적었다. AI 서비스를 붙이지 않아 챗봇 화면은 찍지 않았다.

## 2. 주요 기능

라우트(`uni-place-frontend/src/App.jsx`)와 백엔드 도메인 패키지(`uni-place-backend/src/main/java/org/myweb/uniplace/domain`)에 있는 것만 적는다.

| 영역 | 내용 |
|---|---|
| 계정 | 이메일 가입·로그인, 카카오·Google OAuth2, 얼굴 인식 로그인, 계정·비밀번호 찾기, JWT |
| 탐색 | 방·건물·공용공간 목록과 상세, 필터 |
| 예약 | 방문(투어) 예약, 공용공간 예약, 중복·겹침 방지 규칙, 방문 예약 PIN 보호 |
| 계약·결제 | 계약 신청과 계약서 생성, 월 청구, 카카오페이·네이버페이·토스 결제 연동 코드, 환불 |
| 룸서비스 | 상품·장바구니·주문·결제, 건물별 재고 |
| 커뮤니티·고객센터 | 게시판, 공지, FAQ, Q&A, 민원, 리뷰, 알림 |
| 시설 점검 | 점검 기록과 점검 분석(관리자 화면) |
| 관리자 | 대시보드, 회원·입주자, 건물·방·공용공간, 예약, 계약, 결제·청구·환불, 룸서비스, 민원·Q&A, 배너·제휴사 |
| AI 챗봇 | 입주자·관리자 챗봇, 음성 모드, 문서 인용. **AI 서비스(uniplace-ai)가 있어야 동작한다.** |

## 3. 내 역할 (설진웅)

**git 이력 기준**이다(`git shortlog`, 경로별 `git log`). 작성자 이름은 `SeolJhin`, `JinungSeol`(+ 같은 계정의 `JinUng Seol`, `Seoly`, `Seolly`, `Seol`)이고, 다른 팀원의 작업은 넣지 않았다. 병합 커밋을 뺀 커밋 수이며 `main` 기준이다.

기간을 둘로 나눠 적는다. README 머리의 v1(2026-01-13 ~ 2026-03-31)이 팀 프로젝트 기간이고, 그 뒤(2026-04-10 ~ 2026-12-07)의 커밋은 전부 내 작성자 계정이다.

**v1 팀 기간 (~2026-03-31)** — 내 커밋 / 전체: **242 / 603**. 내 첫 커밋은 2026-01-22이다.

| 경로 | 내 커밋 / 전체 |
|---|---|
| `uni-place-backend` | 126 / 324 |
| `uni-place-frontend` | 106 / 305 |
| `deploy` | 27 / 27 |
| `.github`(워크플로) | 22 / 23 |
| `DB` | 23 / 24 |
| `AI`(이전 전) | 47 / 125 |

- 이 기간 다른 작성자 계정의 커밋(같은 기준, 병합 제외, 경로별): `uni-place-backend`는 `이주용` 112, `hwangza125` 43, `jungbin845`·`jungbin` 43. `uni-place-frontend`는 `이주용` 114, `hwangza125` 34, `jungbin845`·`jungbin` 51. 내 커밋과 합치면 표의 전체(324, 305)와 같다. 계정과 팀원의 대응(`hwangza125`=황현지, `jungbin845`·`jungbin`=이정빈)은 계정 이름으로 짐작한 것이다.
- v1 커밋 메시지로 확인되는 내 작업(일부): 결제 연동, 알림·커뮤니티·관리자 화면 수정, OAuth2 소셜 로그인, Flyway 마이그레이션 시작, CI/CD와 Kubernetes 배포 구성, AI 서비스 초기 구성.

**v1 이후 단독 정비 (2026-04-10 ~ 2026-12-07)** — 66 / 66. 경로별(내 커밋 / 전체): `uni-place-backend` 46 / 46, `uni-place-frontend` 43 / 43, `deploy` 7 / 7, `.github` 6 / 6, `AI` 2 / 2.

- 커밋 메시지로 확인되는 작업(일부): 방문(투어)·공용공간 예약 흐름과 중복 방지, 방문 예약 PIN 보호, 결제 콜백·환불 처리 보강, 관리자 화면 개선, 마이그레이션(V15~V23), CI 검증, Spring Boot 4.2 업그레이드, AI 서비스 연동 계약 정비와 AI 서비스의 별도 저장소 분리.

## 4. 구조

```mermaid
flowchart LR
  U[브라우저] -->|HTTPS| FE[Frontend<br/>React + Vite<br/>nginx로 정적 서빙]
  FE -->|/api| BE[Backend<br/>Spring Boot 4.2 · Java 21]
  BE -->|JDBC · Flyway| DB[(MySQL 8.4)]
  BE -->|내부 토큰 + HTTP| AI[AI 서비스<br/>uniplace-ai · FastAPI]
  AI --> RAG[(Milvus<br/>RAG 검색)]
  BE -.-> PG[결제·OAuth 외부 서비스<br/>카카오페이 · 네이버페이 · 토스 · Google · Kakao]
  subgraph Deploy[배포]
    GH[GitHub Actions / Jenkins] --> IMG[컨테이너 이미지]
    IMG --> K8S[Kubernetes<br/>Argo CD]
  end
```

| 구분 | 기술·버전 |
|---|---|
| 백엔드 | Java 21, Spring Boot 4.2.0, Spring Security(JWT), Spring Data JPA, QueryDSL 5.1, Flyway, Gradle 8.14.4(wrapper) |
| 프런트엔드 | React 19.3.1, Vite, React Router 7, Redux, styled-components, Vitest |
| DB | MySQL 8.4, 마이그레이션 `V1`~`V23` |
| AI | FastAPI 기반 별도 저장소, Milvus(RAG) |
| 배포 | Docker, Kubernetes 매니페스트(`deploy/k8s`), Argo CD(`deploy/argocd`), GitHub Actions·Jenkinsfile |

### AI 서비스

AI 서비스(`AI/`)는 [Dev-Forge-Regime/uniplace-ai](https://github.com/Dev-Forge-Regime/uniplace-ai)로 이력과 함께 옮겼다. 원본은 그 저장소다. 여기의 `AI/`는 배포(`deploy/k8s/ai`)가 uniplace-ai에서 만든 이미지로 바뀔 때까지 남겨 둔 사본이며, `AI/`를 바꾸는 PR은 `AI moved` 검사에서 실패한다.

## 5. 로컬 실행

아래 명령은 Linux에서 실행해 확인했다(2026-12). 확인하지 못한 것은 해당 위치에 따로 적었다.

### 필요한 도구

| 도구 | 버전 | 비고 |
|---|---|---|
| JDK | 21 | Gradle toolchain이 21을 요구한다 |
| Node.js | 22 (확인: 22.x) | npm 사용 |
| Docker | 확인: 29.x | 일회용 MySQL 컨테이너와 백엔드 통합 테스트용 |
| MySQL | 8.4 | 아래처럼 Docker로 띄운다. 로컬에 직접 설치하지 않아도 된다 |

Gradle과 Maven은 설치하지 않아도 된다(`gradlew` 사용).

### 환경 변수 (이름만)

백엔드는 프로세스 환경 변수 또는 `uni-place-backend/.env`(`APP_ENV_FILE`로 경로 변경)에서 읽는다. 예시 파일: `uni-place-backend/.env.example`, `uni-place-frontend/.env.example`. 실제 값은 저장소에 두지 않는다.

- 필수: `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`(32자 이상), `MAIL_USERNAME`, `MAIL_PASSWORD`
- 선택(없어도 기동): `SERVER_PORT`, `SERVER_SERVLET_CONTEXT_PATH`(기본 `/api`), `APP_CORS_ALLOWED_ORIGINS`, `APP_UPLOAD_DIR`, `APP_BASE_URL`, `FRONTEND_URL`, `APP_OAUTH2_REDIRECT_URI`
- 소셜 로그인: `KAKAO_CLIENT_ID`, `KAKAO_CLIENT_SECRET`, `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`
- 결제: `PAYMENT_KAKAO_SECRET_KEY`, `PAYMENT_NAVER_CLIENT_ID`, `PAYMENT_NAVER_CLIENT_SECRET`, `PAYMENT_TOSS_API_KEY`, `PAYMENT_TOSS_SECRET_KEY` 등(`.env.example` 참고)
- AI 연동: `AI_FASTAPI_BASE_URL`, `AI_INTERNAL_TOKEN`
- 프런트엔드: `FRONTEND_PROXY_TARGET`(개발 서버가 `/api`를 넘길 백엔드 주소), `VITE_BACKEND_BASE_URL`(기본 `/api`)

### 한 번에 띄우는 순서

**1) DB — 새로 만들어 버리는 MySQL 컨테이너.** 운영·공유 DB에는 붙지 않는다.

```bash
docker run -d --name uniplace-local-mysql -p 127.0.0.1:3307:3306 \
  -e MYSQL_ROOT_PASSWORD=<임의의 로컬 전용 값> -e MYSQL_DATABASE=student123 \
  -e MYSQL_USER=student123 -e MYSQL_PASSWORD=<임의의 로컬 전용 값> \
  mysql:8.4 --character-set-server=utf8mb4
```

Docker Hub가 429(요청 제한)를 내면 `docker pull mirror.gcr.io/library/mysql:8.4` 후 `docker tag mirror.gcr.io/library/mysql:8.4 mysql:8.4`로 받는다.

스키마와 시드는 **따로 넣지 않는다.** 백엔드가 처음 뜰 때 Flyway가 `src/main/resources/db/migration`의 `V1__init.sql`(스키마)부터 `V23`까지 적용하고, `V2__sample.data.sql`·`V11`이 데모 데이터(회원 58명, 방 165개 등)를 넣는다. 확인한 결과: 빈 DB에서 한 번에 적용되었다. `DB/`의 `.sql` 파일은 수동 작업용 스크립트이고 로컬 실행에는 필요하지 않다.

**2) 백엔드** (포트 8080, 컨텍스트 `/api`)

```bash
cd uni-place-backend
bash gradlew bootJar -x test        # 확인: BUILD SUCCESSFUL
DB_URL='jdbc:mysql://127.0.0.1:3307/student123?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8' \
DB_USERNAME=student123 DB_PASSWORD=<위에서 정한 값> \
JWT_SECRET=<32자 이상 임의 값> MAIL_USERNAME=local@example.test MAIL_PASSWORD=local \
APP_UPLOAD_DIR=/tmp/uniplace-uploads \
APP_CORS_ALLOWED_ORIGINS=http://localhost:3000 \
java -jar build/libs/uni-place-backend-0.0.1-SNAPSHOT.jar
```

확인: `curl "http://localhost:8080/api/auth/check-nickname?nickname=test"`가 200, `GET /api/rooms`가 JSON을 돌려준다. IDE에서 실행할 때의 설정은 [`SPRING_BOOT_APP_RUNBOOK.md`](SPRING_BOOT_APP_RUNBOOK.md)를 본다.

**3) 프런트엔드** (포트 3000)

```bash
cd uni-place-frontend
npm ci
FRONTEND_PROXY_TARGET=http://localhost:8080 VITE_BACKEND_BASE_URL=/api npx vite
```

### 접속 주소와 데모 계정

- 화면: <http://localhost:3000> · API: <http://localhost:8080/api>
- 데모 계정(시드 데이터, 비밀번호는 시드 파일 머리말 기준 모두 `12345678`): 입주자 `user1@uniplace.com`, 관리자 `jinung2@uniplace.com` (로그인은 이메일 + 비밀번호). 위 두 계정으로 로그인되는 것을 확인했다. 시드에는 `user1`~`user…`, 팀원 이름을 딴 `*1`(일반)·`*2`(관리자) 계정이 더 있다.
- 로컬 전용 데모 값이므로 어떤 공유·운영 환경에도 쓰지 않는다.

### AI 서비스 없이 띄우기

`AI_FASTAPI_BASE_URL`을 비워 두면 AI 서비스 없이 백엔드가 정상 기동하고, 위 화면(방·예약·룸서비스·관리자)이 모두 동작한다. 챗봇·AI 추천·점검 분석·문서 생성처럼 AI 서비스를 부르는 기능은 응답을 받지 못한다. 확인한 것: AI 없이 기동 성공. 챗봇 응답은 확인하지 않았다(`POST /api/ai/chat`이 공지를 문맥으로 읽을 때 정렬 열 이름 때문에 HTTP 500을 내던 문제는 main의 #57에서 고쳤다). 챗봇까지 띄우려면 [uniplace-ai](https://github.com/Dev-Forge-Regime/uniplace-ai)를 따로 실행하고 `AI_FASTAPI_BASE_URL`·`AI_INTERNAL_TOKEN`을 맞춘다. 그 서비스는 이 문서를 쓰며 실행해 보지 않았다.

### 테스트

2026년 12월 22일 한국시간 기준 [전체 백엔드와 Flyway 업그레이드 검사](https://github.com/Dev-Forge-Regime/IBM-1st-Project/actions/runs/51075978316)가 통과했다. 백엔드와 브라우저 시나리오에는 Docker가 필요하다. 아래 명령은 저장소 루트에서 각각 실행한다.

| 명령 | 확인 결과 |
|---|---|
| `cd uni-place-backend && bash gradlew test` | Spring과 MySQL 검사 통과 |
| `cd uni-place-frontend && npm test -- --maxWorkers=2` | 377건 통과 |
| `cd uni-place-frontend && npm run lint && npm run build` | 정적 검사와 빌드 통과 |
| `cd uni-place-frontend && CHROMIUM_PATH=/usr/bin/chromium npm run test:e2e:booking -- --contracts` | 긴급 민원과 답변 재전송, 첨부 권한, 주문 복구, 월세 결제 통신 오류 등 11건 통과 |

Chromium이 다른 경로에 있다면 `CHROMIUM_PATH`를 설치 위치에 맞춘다. Spring과 FastAPI를 함께 검사하는 절차는 [AI 실행 안내](https://github.com/Dev-Forge-Regime/uniplace-ai/tree/docs/review-guide#4-5-테스트-확인함)에 있다.

### 자주 막히는 곳

- **로그인이 403.** 백엔드의 CORS 허용 목록(`APP_CORS_ALLOWED_ORIGINS`)과 브라우저 주소가 달라서다. `localhost:3000`으로 열고 `http://localhost:3000`을 허용했다면 `127.0.0.1:3000`으로 접속하면 403이 난다. 접속 주소와 허용 목록을 같게 쓴다.
- **방 사진이 안 보인다.** 시드가 외부 이미지 주소를 쓴다. 인터넷이 되지 않는 환경에서는 자리표시 아이콘으로 보인다.
- **API가 404 HTML로 나온다.** 컨텍스트 경로가 `/api`인지, 프런트의 `FRONTEND_PROXY_TARGET`이 맞는지 확인한다. 라우트가 옛 것 같으면 clean 빌드 후 다시 띄운다([런북](SPRING_BOOT_APP_RUNBOOK.md)).
- **JWT 비밀 키 오류.** `JWT_SECRET`은 32자 이상이어야 한다.
- **MySQL 429(이미지 받기 제한).** 위 "DB" 단계의 미러 이미지 방법을 쓴다.
- **포트 충돌.** 3306이 쓰이고 있으면 컨테이너를 다른 호스트 포트(예: 3307)로 열고 `DB_URL`을 맞춘다.

## 6. 저장소 구조

```text
uni-place-backend/    Spring Boot 백엔드 (도메인별 패키지, Flyway 마이그레이션, 테스트)
uni-place-frontend/   React + Vite 프런트엔드 (features/<영역>, e2e)
DB/                   수동 SQL 스크립트와 ERD (런타임 스키마는 Flyway)
deploy/               Kubernetes 매니페스트, Argo CD Application
AI/                   AI 서비스 사본 (원본은 uniplace-ai)
.github/workflows/    PR 검증, 이미지 빌드, 프런트 정적 배포 등
docs/review/images/   이 README의 실행 화면
```

## 7. 더 읽을 문서

- [`SPRING_BOOT_APP_RUNBOOK.md`](SPRING_BOOT_APP_RUNBOOK.md) — IDE 실행 설정과 스모크 체크, 예약 PIN 마이그레이션 절차
- [`deploy/README.md`](deploy/README.md) — Kubernetes·Argo CD 배포, MySQL 복원 검사
- [uniplace-ai](https://github.com/Dev-Forge-Regime/uniplace-ai) — AI 서비스 저장소
