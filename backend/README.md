# backend

MeterEngine 미터링 엔진 API 서버. 이벤트 수집, 집계, rating, 인보이스 생성을 담당한다.

- Java 25 + Spring Boot 4 + Gradle Kotlin DSL. 버전의 정본은 `gradle/libs.versions.toml`이다.
- PostgreSQL 단일 저장소. Spring Data JPA로 접근하고 집계는 사전 집계 없이 SQL로 계산한다.
- 스키마 마이그레이션은 Flyway. 파일은 `src/main/resources/db/migration/`에 있고 기동 때 자동 적용된다.
- 엔티티는 스키마를 만들지 않는다 (`spring.jpa.hibernate.ddl-auto=validate`).
- 청구 메일 본문은 Thymeleaf 템플릿(`src/main/resources/templates/mail/`)으로 만든다.
- API 계약의 정본은 `openapi.yaml`이고 빌드가 다시 만든다.
- 테스트는 JUnit 5 + AssertJ + Testcontainers. DB가 필요한 테스트는 PostgreSQL 컨테이너로 돈다. ClickHouse 저장소의 테스트는 ClickHouse 컨테이너(`clickhouse/clickhouse-server:26.8`)로 돈다.
- 포맷은 Spotless + google-java-format, 이름 케이스는 Checkstyle. CI가 검사한다.
- 코드와 문서 작성 규칙은 `docs/contributing/`에 있다.

## 사전 준비

- JDK 25.
- Docker Desktop (Compose 포함). 실행, 빌드, 테스트가 모두 컨테이너를 쓴다.

## 실행

```bash
cd backend
./gradlew bootRun
```

- 루트 `docker-compose.yml`의 PostgreSQL을 먼저 띄우고 서버를 시작한다 (spring-boot-docker-compose).
  - `backend/compose.yaml`이 루트 정의를 가리키는 include라 작업 디렉터리가 `backend/`든 레포 루트든 같게 동작한다.
- `bootRun`은 `local` 프로파일로 뜬다. 로컬 계정과 키(아래 "로컬 계정과 키")는 이 프로파일에서만 DB에 들어간다.
  - IDE에서 `MeterEngineApplication`을 직접 실행할 때는 실행 설정에 `local` 프로파일을 지정한다.
- http://localhost:8080 에서 열린다. API 문서 UI는 http://localhost:8080/scalar
- 뜬 것을 확인한다.

```bash
curl -s http://localhost:8080/actuator/health
curl -s http://localhost:8080/v1/customers \
  -H 'Authorization: Bearer me_test_wiCp766QYNqhyYm4Z7Xq9wYosNvQCeVC'
```

- 예제 키는 데모 도입사 테스트 환경의 로컬 키라 로컬 시드의 고객이 보인다.
- DB만 필요하면 레포 루트에서 띄운다.

```bash
docker compose up -d
```

## 빌드와 테스트

```bash
cd backend
./gradlew build          # 컴파일, 포맷 검사, 이름 검사, 테스트, openapi.yaml 생성
./gradlew test
./gradlew spotlessApply  # 포맷 자동 적용
```

- `build`와 `test`는 Docker 데몬이 떠 있어야 한다 (Testcontainers).
- `build`가 `openapi.yaml`을 다시 만든다. 컨트롤러나 DTO를 건드렸으면 빌드 뒤 `git status`에 뜬 이 파일을 같은 커밋에 넣는다.
  - 빠뜨리면 CI가 실패한다. CI는 빌드 뒤 이 파일이 커밋된 것과 다른지 본다.
- `--tests` 필터를 건 실행은 생성 테스트를 건너뛰므로 `openapi.yaml`이 갱신되지 않는다. 커밋된 파일은 그대로 남는다.
- 통합 테스트의 MockMvc는 보안 필터를 거치게 만든다.

```java
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

mvc = MockMvcTester.from(webApplicationContext, builder -> builder.apply(springSecurity()).build());
```

- 자격은 `com.meterengine.TestCredentials`로 넣고 돌려받은 값을 `Authorization` 헤더에 싣는다.
  - `issueApiKey(jdbcTemplate, organizationId, "test", "ingest", "read")`: 첫 값이 `live`나 `test`면 모드이고 나머지는 스코프다. 모드를 빼면 live, 스코프를 빼면 admin과 payments다.
  - `issueMemberSession(jdbcTemplate, organizationId)`: 그 도입사 소속 member의 세션. `issueOperatorSession(jdbcTemplate)`: 소속 없는 operator의 세션.

## 컨테이너 이미지

배포용 실행 이미지는 `Dockerfile`이 만든다. 로컬 개발은 이 이미지를 쓰지 않는다.

```bash
cd backend
docker build -t meterengine-backend .
```

- 멀티 스테이지라 실행 이미지에는 JRE와 jar만 들어간다. 이미지 빌드 중에는 테스트를 돌리지 않는다.
- DB 접속 정보는 이미지에 굽지 않는다. 아래 "설정"의 환경변수로 받는다.

## 설정

`application.properties`에 DB 접속 정보(URL, 계정)가 없다. 컨테이너로 띄우면 아래 환경변수가 DB에 붙는 유일한 경로다.

| 환경변수 | 용도 | 기본값 |
| --- | --- | --- |
| `SPRING_DATASOURCE_URL` | DB 접속 URL (`jdbc:postgresql://<host>:5432/meterengine`) | 없음 |
| `SPRING_DATASOURCE_USERNAME` | DB 사용자 | 없음 |
| `SPRING_DATASOURCE_PASSWORD` | DB 비밀번호 | 없음 |
| `CLICKHOUSE_URL` | ClickHouse의 HTTP 주소 | `http://localhost:8123` |
| `CLICKHOUSE_USERNAME`, `CLICKHOUSE_PASSWORD` | ClickHouse 계정 | 루트 `docker-compose.yml`의 clickhouse와 같은 값 |
| `CLICKHOUSE_DATABASE` | 이벤트 표가 있는 ClickHouse 데이터베이스 | `default` |
| `EVENT_DUPLICATE_WINDOW_SIZE` | 중복 확인 창이 번호를 기억하는 시간(예: `1h`). 비우면 창을 두지 않는다 | 비어 있음 |
| `REDIS_URL` | 중복 확인 창이 쓰는 Redis의 주소. 창을 둘 때만 붙는다 | `redis://localhost:6379` |

- `./gradlew bootRun`은 spring-boot-docker-compose가 커넥션을 만들어 주므로 datasource 변수를 주지 않아도 된다.
- ClickHouse에는 전환 단계가 1 이상일 때만 붙는다. 단계가 0이면 ClickHouse가 없어도 서버가 뜨고 그대로 동작한다. 로컬에서 단계를 올려 보려면 `docker compose --profile clickhouse up -d`로 ClickHouse를 띄운다. 처음 뜰 때 `src/main/resources/clickhouse/event.sql`로 이벤트 표가 만들어진다.
- ClickHouse에 이벤트를 넣을 때 최상위 속성의 값을 글자로 꺼내 `property_texts`, `decimal_properties`, `oversized_number_properties` 열에 함께 넣는다. ClickHouse의 JSON 함수가 숫자를 실수로 거쳐 자릿수를 바꾸기 때문이다. `event.sql`은 표가 없을 때만 만들므로, 이 열이 없는 표가 이미 있으면 표를 지우고 다시 만든 뒤 이벤트를 다시 옮긴다.
- ClickHouse의 이벤트 표는 사용량 조회가 거르는 순서(조직, 환경, 종류, 고객, 발생 시각, 번호)로 정렬한다. 넣기 전에 번호로 찾는 조회는 `transaction_id`의 블룸 필터 인덱스로 건너뛴다. 병합이 하나로 줄이는 것은 모든 정렬 키가 같은 행(재전송)뿐이고, 번호만 같은 이벤트는 넣기 전의 번호 찾기가 막는다. 고른 근거는 [`measurements/sort-key`](../measurements/sort-key/README.md)에 있다. 정렬 키가 다른 표가 이미 있으면 위와 같이 다시 만들고 옮긴다.
- 배포할 때는 `deploy/compose.prod.yml`이 위 변수를 필수로 걸어 주입하고 값은 SSM Parameter Store에서 온다. 등록 절차는 `deploy/README.md`.
- 홈 인사이트는 매일 05:00(KST)에 모든 조직 것을 계산해 저장소에 올린다. 저장소는 `INSIGHTS_STORE`로 고르며 `file`(기본, `INSIGHTS_DIRECTORY` 아래 파일. 로컬 개발용)과 `s3`(`INSIGHTS_BUCKET` 버킷, 리전은 `INSIGHTS_S3_REGION`)가 있다. 서버는 조회가 온 조직 것만 저장소에서 읽어 메모리에 들고 있다가 다음 계산 시각에 버린다. 저장소에 오늘 값이 없으면 그 자리에서 DB로 계산해 올린다.
- DB 쿼리 응답은 30초까지만 기다린다(`spring.datasource.hikari.data-source-properties.socketTimeout`). DB가 답 없이 끊겨도 커넥션이 묶이지 않고 풀려 앱이 회복한다.
- actuator는 health와 prometheus만 노출한다 (`management.endpoints.web.exposure.include`).
- 인보이스 자동 확정은 `INVOICE_AUTO_FINALIZE_ENABLED=true`일 때만 돈다(기본 끔). 배포 서버에서는 SSM 파라미터 `invoice-auto-finalize-enabled`로 켠다. 켜면 다음 04:00 KST 실행이 확정 시각(다음 달 2일 04:00 KST)이 지난 과거 달을 모든 환경에서 확정하므로, 켜기 전에 그 달들을 확정해도 되는지 확인한다.
- `CRYPTO_ENCRYPTION_KEY`는 운영 기본값이 없는 필수 값이다. 토스페이먼츠 시크릿 키, 빌링키, 웹훅 서명 비밀값을 DB에 AES-GCM으로 암호화하는 키로, 32바이트를 base64로 준다. `local` 프로파일만 개발용 값을 쓴다. 값을 바꾸면 이미 저장한 암호문을 풀지 못해 결제와 카드 등록이 실패하고, 웹훅 전송은 `secret_unavailable`로 실패한다. 배포 값은 `deploy/README.md`의 `crypto-encryption-key`다.
- `meterengine.webhook.enabled`(기본 true)를 false로 두면 웹훅 발송 작업과 그 작업 등록만 멈춘다. 엔드포인트 등록, 시험 통보, 통보 적재는 계속되고, 다시 켜면 쌓인 전송을 차례로 보낸다.
- `meterengine.webhook.allow-private-network`(기본 false)를 true로 두면 http와 사설망 주소로도 통보를 보낸다. `local` 프로파일과 시험만 켠다.
- 오류 문구의 언어는 `spring.web.locale=ko`, `spring.web.locale-resolver=fixed`로 고정한다. `Accept-Language`가 무엇이든 한국어가 나간다.

### 가입 이메일 인증과 캡차

메일은 가입 인증에만 쓴다. 인증(`EMAIL_VERIFICATION_ENABLED`)과 캡차(`TURNSTILE_ENABLED`)는 기본이 꺼짐이고 발송기(`MAIL_SENDER`)는 기본이 로그만 남기는 `log`라, 그대로 두면 가입과 로그인이 이 기능 전과 같다.

| 환경변수 | 용도 | 기본값 |
| --- | --- | --- |
| `EMAIL_VERIFICATION_ENABLED` | true면 가입한 계정을 인증 전 상태로 만들고 인증 메일을 보낸다. 인증 전 로그인은 403 `email_not_verified` | `false` |
| `EMAIL_VERIFICATION_TTL` | 인증 링크의 유효 시간. 1분에서 7일 | `24h` |
| `METERENGINE_PUBLIC_ORIGIN` | 메일 속 링크의 origin(`<값>/email-verifications/<토큰>`). 프론트의 공개 주소다 | `http://localhost:3000` |
| `MAIL_SENDER` | `log`는 보내지 않고 받는 주소와 본문(링크 포함)을 INFO 로그로 남긴다. `ses`는 Amazon SES로 보낸다 | `log` |
| `MAIL_FROM` | 보내는 주소. `ses`일 때 비면 기동하지 않는다 | 없음 |
| `MAIL_SES_REGION` | SES 리전 | `ap-northeast-2` |
| `TURNSTILE_ENABLED` | true면 가입과 인증 메일 다시 보내기가 `turnstile_token`을 Cloudflare Siteverify로 확인한다 | `false` |
| `TURNSTILE_SECRET_KEY` | Turnstile 위젯의 비밀 키. 켰는데 비면 기동하지 않는다 | 없음 |
| `TURNSTILE_ALLOWED_HOSTNAMES` | 받아 줄 위젯 hostname, 쉼표로 여럿. 켰는데 비면 기동하지 않는다 | 없음 |

- 인증을 끈 동안 가입한 계정은 바로 인증된 것으로 저장된다. 나중에 켜도 그 계정은 막히지 않는다. 운영자가 만든 계정, 초대로 만든 계정, SQL로 넣은 계정도 인증된 것으로 둔다.
- 메일은 가입이나 다시 보내기 트랜잭션이 커밋된 뒤 발송 스레드(2개, 대기열 100)에 넘겨 보낸다. 응답은 발송을 기다리지 않고, 롤백되면 보내지 않는다. SES 호출은 시도마다 4초, 모두 10초에서 끊는다.
- 보내지 못하거나 대기열이 차서 버리면 가입은 그대로 201이고 WARN 로그(`Email verification mail failed`, `dropped`)와 지표 `meterengine.email.verification.send{outcome="failure"}`가 남는다. 서버가 내려갈 때 대기 중이던 메일은 잃는다. 사용자는 `POST /v1/email-verifications`로 다시 받는다. 로그에는 받는 주소 대신 SHA-256 해시 앞 12자만 남긴다.
- 지표의 `outcome`은 `success`(SES가 받음), `logged`(`log` 발송기라 보내지 않음), `failure`다. 인증을 켰는데 발송기가 `log`이면 기동할 때 WARN을 한 번 남긴다. 그 상태로는 새 가입자가 메일을 받지 못해 로그인하지 못한다.
- 인증 토큰은 `me_verify_`와 영문 대소문자와 숫자 32자이고, 서버는 SHA-256 해시만 둔다. 만료 전에 한 번만 쓸 수 있고, 다시 보내도 앞서 보낸 링크는 만료까지 쓸 수 있다.
- SES 자격 증명은 AWS SDK 기본 체인이 찾는다. 배포 서버에서는 EC2 인스턴스 역할이다. 로컬에서 `ses`로 띄우지 않는다.
- 캡차는 요청 수 제한을 본 뒤에 확인한다. 토큰이 없거나 확인에 실패하면 400 `captcha_failed`, Siteverify가 4초(연결 1초, 읽기 3초) 안에 답하지 않거나 오류를 주면 가입을 받지 않고 503 `captcha_unavailable`이다. 로그인에는 캡차가 없다.
- Siteverify 응답에 `action`이 있으면 가입은 `signup`, 다시 받기는 `email_verification`이어야 한다. 다르면 400 `captcha_failed`다. 시험 키의 응답에는 `action`이 없어 이 비교를 건너뛴다(Cloudflare Testing 문서). 성공 응답에 `hostname`이 없어도 `captcha_failed`다.
- Turnstile 시험 키(사이트 키 `1x00000000000000000000AA`, 비밀 키 `1x0000000000000000000000000000000AA`)는 늘 통과하고 hostname을 `example.com`으로 준다. 로컬에서 켤 때는 `TURNSTILE_ALLOWED_HOSTNAMES=example.com`으로 둔다.

### 실제 환경 이용 신청

가입한 도입사는 테스트 환경만 쓴다. 실제 환경은 도입사가 낸 이용 신청을 운영자가 승인하면 열린다.

| 환경변수 | 용도 | 기본값 |
| --- | --- | --- |
| `BUSINESS_REGISTRATION_LOOKUP_ENABLED` | true면 신청을 받을 때 국세청 사업자 상태조회(공공데이터포털)로 사업자등록번호를 확인한다. 켰는데 인증키가 비면 기동하지 않는다 | `false` |
| `NTS_SERVICE_KEY` | 공공데이터포털에서 받은 인증키 | 없음 |

- 신청(`POST /v1/organization/live-environment-applications`, `admin` 권한)은 사업자등록번호, 토스페이먼츠 상점아이디, 실결제 클라이언트 키와 시크릿 키를 받는다. 잠긴 도입사의 요청이므로 `X-MeterEngine-Environment: test`로 보낸다.
- 검사는 사업자등록번호의 검증 숫자, 국세청 상태조회, 토스페이먼츠 키 확인 순서다. 하나라도 걸리면 신청을 남기지 않고 그 자리에서 거절한다.
  - 등록되지 않은 번호와 폐업한 사업자는 400 `invalid_business_registration_number`다. 휴업은 받고 `business_status`를 `suspended`로 남긴다.
  - 국세청이 4초(연결 1초, 읽기 3초) 안에 답하지 않거나 오류를 주면 신청은 받고 `business_status`를 `unchecked`로 남긴다. 조회를 끈 서버의 신청은 모두 `unchecked`다.
  - 키가 `live_ck_`, `live_sk_`로 시작하지 않거나 토스페이먼츠가 거절하면 400 `invalid_toss_payments_credential`, 토스페이먼츠가 답하지 않으면 503 `toss_payments_unavailable`이다.
- 검사를 통과한 키는 신청에만 둔다(시크릿 키는 암호화한다). 승인하면 도입사의 실제 환경 토스페이먼츠 키로 옮기고, 거절하면 지운다. 승인 전에는 결제와 대사에 쓰이지 않는다. 승인할 때는 토스페이먼츠에 다시 묻지 않는다.
- 도입사마다 검토 대기 신청은 하나다. 대기 중에 다시 내면 409 `live_environment_application_in_progress`, 이미 열린 도입사는 409 `live_environment_already_open`이다. 거절된 뒤에는 다시 낼 수 있다.
- 신청 시도는 도입사마다 30분에 10번까지다. 넘으면 429 `rate_limit_exceeded`와 초 단위 `Retry-After`를 돌려주고 국세청과 토스페이먼츠를 부르지 않는다. 검사에서 거절돼 신청이 남지 않는 시도도 센다. 검증 숫자가 틀린 번호와 위의 409는 밖을 부르지 않아 세지 않는다. 로그인, 가입과 같은 DB 표에 세어 서버끼리 공유하고, `METERENGINE_AUTH_RATE_LIMIT_ENABLED`를 끄면 같이 꺼진다.
- 가입 승인을 받던 때에 만들어진 가입 대기 도입사는 운영자가 가입을 승인하면 가입한 도입사처럼 실제 환경이 잠긴다.
- 운영자는 `GET /v1/live-environment-applications`로 신청과 국세청 조회 결과를 보고, `PUT /v1/live-environment-applications/{id}/status`로 승인하거나 사유를 적어 거절한다. 검토를 마친 신청을 다시 바꾸면 409 `live_environment_application_already_reviewed`다.
- 승인한 뒤 실제 환경의 토스페이먼츠 결제 응답에서 처음 본 상점아이디(`mId`)를 신청에 남긴다. 신청한 값과 다르면 감사 기록 `live_environment_merchant_id_mismatched`를 남기고 운영자 목록에 보인다. 결제는 막지 않는다.
- 시험과 로컬은 조회를 꺼 둔다. 국세청과 토스페이먼츠의 실제 키로 부르는 시험은 없다.

### 수집 경로 예열

기동할 때 readiness를 열기 전에 자기 서버(`127.0.0.1`)의 수집 API를 불러 데운다. ALB는 readiness가 200인 서버에만 보내므로 새 서버가 받자마자 느려지지 않는다.

| 환경변수 | 용도 | 기본값 |
| --- | --- | --- |
| `INGEST_WARMUP_API_KEY` | 예열 도입사의 ingest 키 원문. 비면 예열을 건너뛴다 | 없음 |
| `INGEST_WARMUP_ORGANIZATION_ID` | 예열 도입사 id. 요청마다 `X-MeterEngine-Organization-Id`로 실어 키가 다른 도입사 것이면 403으로 멈춘다 | 없음 |
| `INGEST_WARMUP_CUSTOMER_ID` | 예열 고객 id | 없음 |
| `INGEST_WARMUP_REQUESTS` | 보낼 요청 수 | `1000` |
| `INGEST_WARMUP_TIME_LIMIT` | 시간 상한. 요청 수와 둘 중 먼저 닿는 쪽에서 멈춘다. 단위가 없으면 초다 | `20s` |

- 단건 `POST /v1/events`와 원소 하나짜리 `POST /v1/event-batches`를 번갈아 보낸다. 기본값이면 반씩이다.
- 모든 이벤트가 같은 `transaction_id`(`meterengine-warmup`)를 써서 환경마다 이벤트가 한 행만 남는다. type은 `meterengine_warmup`이다.
- 2xx가 아닌 응답, 묶음 원소의 거절, 연결 실패, UUID가 아닌 id는 실패다. 첫 실패에서 멈추고 WARN 로그와 원인 스택을 남긴 뒤 기동을 이어간다. 키 원문은 로그에 남기지 않는다.
- 예열 고객 id가 그 키의 환경에 없으면 값을 고칠 때까지 기동마다 예열 도입사에 `event_rejection` 행이 하나씩 남는다. 키나 도입사가 틀린 401, 403은 아무 행도 남기지 않는다.
- 키가 비면 `Ingest warm-up skipped: no api key`, 끝나면 `Ingest warm-up finished: requests=<수>, elapsed=<밀리초>ms`를 INFO로 남긴다.
- 시험 설정은 키를 비워 예열을 끈다. 예열 도입사와 키를 만드는 절차와 끄는 법은 `deploy/README.md` "수집 경로 예열".

## 인증

- `/v1` 요청은 `Authorization: Bearer <값>`으로 인증한다. 값은 API 키(`me_live_`, `me_test_`)나 로그인 세션 토큰(`me_session_`)이고, 도입사는 키나 세션이 정한다.
- 로그인과 가입, 인증 메일 다시 보내기와 이메일 인증, 초대 확인과 수락, 헬스체크, 메트릭과 API 문서는 공개다. 카드 등록은 일회용 토큰, 고객 인보이스 조회는 만료와 폐기가 가능한 조회 토큰으로 인증한다. 토스 웹훅은 PG 상태 재조회로 검증한다. 나머지 도입사 요청은 세션이나 API 키가 필요하다.
- 사용자와 API 키의 권한은 `read`(조회), `ingest`(고객 등록과 이벤트 수집), `admin`(업무 관리), `payments`(결제 요청과 취소)이며 `admin`은 `read`와 `ingest`를 포함하고 `payments`는 포함하지 않는다. 로그인 사용자는 선택한 도입사의 소속 권한을 쓰고, 변경한 권한은 기존 세션의 다음 요청부터 적용된다.
- 새 사용자와 초대의 기본 권한은 `read`다. 대표관리자는 사용자와 초대, 소속별 권한을 관리하며 관리 권한을 유지한다. 플랫폼 도입사와 사용자 관리는 별도의 `operator` 역할이 필요하다.
- 대표관리자가 없는 도입사는 사용자와 초대를 관리할 사람이 없다. 가입은 대표관리자를 한 명 만들고 마지막 대표관리자는 낮추거나 뗄 수 없어(409 `last_owner_required`), SQL로 넣은 도입사(데모 도입사)에서만 생긴다. 운영자가 계정을 도입사에 붙이는 API는 없으므로 DB에서 고친다. 첫 쿼리로 찾고, 둘째 쿼리로 그 도입사의 구성원 한 명을 대표관리자로 올린다. 구성원이 한 명도 없는 도입사는 올릴 사람이 없다. 그 도입사를 쓰려면 가입으로 새로 만든다.

  ```sql
  SELECT o.id, o.name
  FROM organization o
  WHERE NOT EXISTS (
    SELECT 1 FROM organization_member m
    WHERE m.organization_id = o.id AND m.role = 'owner' AND m.revoked_at IS NULL)
  ORDER BY o.name;

  UPDATE organization_member
  SET role = 'owner', scopes = ARRAY['admin', 'payments']::VARCHAR[]
  WHERE organization_id = '<도입사 id>' AND user_account_id = '<계정 id>' AND revoked_at IS NULL;
  ```

- API 키는 로그인 관리 권한으로 발급, 폐기와 스코프를 변경한다. 조회 세션은 메타데이터만 읽고 API 키 자체는 키 관리 API를 부를 수 없다. 키의 권한 변경은 같은 원문으로 다음 요청부터 반영하며, 폐기하거나 만료된 키는 변경할 수 없다. 원문, 수명, 모드와 레이트 한도는 유지한다.
- 원문은 발급 응답에만 나오고 다시 볼 수 없다(서버는 해시만 둔다).
- 토스페이먼츠 키 저장과 보관, 결제 모드 변경, 공급자 정보 변경도 로그인 관리 권한으로만 한다. API 키로는 부를 수 없다.
- 업무 환경은 `X-MeterEngine-Environment: test|live`로 지정한다. 생략하면 기존 데이터 범위다. 새 환경 키는 발급 환경에 고정되며 헤더를 생략해도 그 환경을 쓴다. 다른 환경을 명시하면 거절한다. 기존 키의 test/live 접두사는 격리를 뜻하지 않으며 기존 키로 새 환경에 접근할 수 없다.
- 가입한 도입사는 바로 active이고 실제 환경이 잠겨 있다(`organization.live_environment_opened_at`이 NULL). 잠긴 동안 로그인 세션의 도입사 범위 요청은 `X-MeterEngine-Environment: test`일 때만 통과하고, 헤더를 생략하거나 `live`를 보내면 403 `live_environment_locked`다. API 키 요청은 이 검사를 다시 보지 않지만, 잠긴 동안에는 테스트 환경 키만 발급할 수 있다.
- 실제 환경은 이용 신청을 운영자가 승인하면 열리고 다시 잠기지 않는다. 아래 "실제 환경 이용 신청" 참조.
- 고객, 수집, 미터와 가격, 집계와 청구, 카드와 결제, 공급자 설정, 웹훅과 메일 기록, 업무 감사와 진단을 환경별로 분리한다. 같은 고객 외부 ID, 미터 코드, 거래 ID와 멱등키를 각 환경에서 독립적으로 사용할 수 있다. 계정과 소속, 사용자 권한은 도입사 공통이다. 소속, 초대, 권한, 세션과 계정의 감사 기록은 환경을 붙이지 않고 모든 환경의 감사 조회에 함께 보인다.
- 테스트 환경은 테스트 PG 키만, 실제 환경은 실제 PG 키만 사용한다. 등록 링크, 결제, 취소, 콜백과 예약 작업은 기록에 저장한 환경과 PG 키 버전을 사용한다. 해당 환경의 키가 없으면 결제를 거절한다.
- V48은 기존 원장을 독립된 legacy 범위로 보존하고 같은 환경 참조를 FK로 검사한다. 기존 자료를 test/live에 배정하거나 복사하지 않는다. 운영 DB에는 백업 후 적용하고 원장 값과 관계를 대조한다.
- 로그인 세션은 요청마다 환경을 지정한다. `X-MeterEngine-Organization-Id`를 보내면 현재 세션의 도입사와 같은지 확인한다. 환경 선택은 공유 세션 상태를 바꾸지 않는다. 기존 데이터의 결제 요청은 API 키 모드와 도입사의 현재 PG 모드가 같아야 한다.
- 세션은 로그인 뒤 12시간에 끝난다(`meterengine.session.ttl`). 키를 교체하면 옛 키는 24시간 더 쓸 수 있다(`meterengine.api-key.replacement-grace`).
- API 키 인증과 도입사 상태 확인은 서버 메모리의 키 테이블로만 한다. 테이블에 없는 키는 DB에 묻지 않고 401이다. 발급, 폐기, 권한 변경, 도입사 정지와 재개는 그 요청을 처리한 서버에는 커밋 직후, 다른 서버에는 테이블을 다시 읽는 30초 안에 반영된다(`meterengine.api-key.table-refresh-interval`). 새 키는 발급 뒤 30초 안에 모든 서버에서 쓸 수 있다. 서버는 테이블을 다 채운 뒤에 트래픽을 받는다.

### 공개 인증 요청 제한

로그인과 가입은 DB에 공유하는 IP별, 계정별 고정 구간 한도를 모두 적용한다. 기본값은 로그인 IP 100회/계정 10회(5분), 가입 IP 20회/계정 3회(30분)다. 인증 메일 다시 보내기는 가입과 같은 한도와 구간을 쓰되 따로 센다. 정상 로그인도 계산하며, 제한 시 429와 초 단위 `Retry-After`를 반환한다. 로그인 계정 한도는 계정과 IP 쌍으로 세고, 모든 IP를 합친 계정 전체 시도는 계정 한도의 10배까지 받는다. IP 한도를 넘은 요청은 계정 한도에 세지 않는다. JSON 파싱과 입력 형식 검증에 실패한 요청은 이 한도에 넣지 않으며 요청 감사에는 남는다.

`METERENGINE_AUTH_RATE_LIMIT_LOGIN_IP_LIMIT`, `LOGIN_ACCOUNT_LIMIT`, `LOGIN_WINDOW`, `SIGNUP_IP_LIMIT`, `SIGNUP_ACCOUNT_LIMIT`, `SIGNUP_WINDOW`는 공통 접두사 `METERENGINE_AUTH_RATE_LIMIT_`를 쓴다. `METERENGINE_AUTH_RATE_LIMIT_ENABLED` 기본값은 true다.

`METERENGINE_AUTH_RATE_LIMIT_TRUSTED_PROXIES`에는 실제 역방향 프록시의 IP/CIDR만 쉼표로 지정한다. 기본값은 비어 있으며, 신뢰한 직접 연결에서만 숫자 IP인 `X-MeterEngine-Client-IP`를 사용한다. 그 외에는 접속 상대 IP를 쓴다. 임의의 `X-Forwarded-For`나 전체 사설망을 신뢰하지 않는다. 프록시를 신뢰하지 않으면 프록시 뒤 사용자들이 같은 IP 한도를 공유한다.

`METERENGINE_AUTH_RATE_LIMIT_LOAD_BALANCERS`에는 앞단 부하 분산기(ALB)가 접속하는 IP/CIDR만 쉼표로 지정한다. 기본값은 비어 있다. 이 대역에서 온 연결은 `X-Forwarded-For`가 한 줄이고 맨 오른쪽 값이 숫자 IP일 때 그 값을 쓰고 `X-MeterEngine-Client-IP`는 읽지 않는다. 줄이 여러 개이거나 숫자 IP가 아니면 접속 상대 IP를 쓴다.

### 서버 조회

고객, 미터, 가격, 사용량, 청구 예정액과 인보이스는 기존 목록 API 외에 `/search`, `/export`를 제공한다. 새 검색 페이지는 1부터 시작하며, CSV는 같은 조건의 전체 결과를 최대 10,000행까지 제공한다. 선택지와 조회 가능한 월도 서버에서 조회한다. 이벤트도 `/v1/events/export`에서 같은 기간과 필터로 내보내며 `include_properties=true`일 때 원본 JSON 열을 포함한다. CSV는 UTF-8 BOM을 포함한다. 세부 조건과 응답은 `openapi.yaml`을 따른다.

수집한 이벤트의 매핑 문제는 `/v1/event-issues/search`, 거절된 수집의 안전한 메타데이터는 `/v1/event-rejections/search`에서 본다. 검색, 선택지, 월, CSV와 매핑 진단에도 같은 환경 경계를 적용한다. 새 거절 기록은 배포 이후부터 쌓이며 과거 실패 요청을 복원하지 않는다.

페이지 번호의 시작은 경로 이름이 아니라 엔드포인트마다 정한다. 위 목록 자원의 `/search`는 1부터, `/v1/event-issues/search`와 `/v1/event-rejections/search`는 이벤트, 감사, 웹훅 목록처럼 0부터 센다. 각 파라미터 설명에 기준을 적는다.

매핑 진단과 사용량 화면은 요청마다 미터 수만큼 그 달 이벤트를 다시 집계한다. event 표의 `(organization_id, environment_scope_id, occurred_at)` 인덱스로 그 달 행만 읽지만 미터 수만큼 다시 읽으므로, 한 달 이벤트가 많은 도입사는 이 조회가 느려질 수 있다.

### 로컬 계정과 키

| 구분 | 값 | 비밀번호 | 내용 |
| --- | --- | --- | --- |
| live 키 | `me_live_QouOFuCiJyAbC0VGK1ltUCkG4IZM2LtA` | | 데모 도입사 실제 환경, admin과 payments 스코프 |
| test 키 | `me_test_wiCp766QYNqhyYm4Z7Xq9wYosNvQCeVC` | | 데모 도입사 테스트 환경, admin과 payments 스코프. 로컬 시드가 이 환경에 있다. 데모 CLI의 기본값 |
| member | `member@meterengine.local` | `local-member-password` | 데모 도입사와 `로컬 두 번째 도입사`의 대표관리자 |
| operator | `operator@meterengine.local` | `local-operator-password` | 소속이 없어 로그인하면 도입사가 없다 |

- 정본은 `src/main/resources/db/local/R__local_credentials.sql`이다.
- 시드가 기존 데이터(legacy)에 있던 로컬 DB는 기동해도 legacy 고객을 옮기지 않아 테스트 환경에 고객이 없다. 레포 루트에서 `docker compose down -v`로 볼륨을 지우고 다시 띄운다.

### 부트스트랩

기동할 때 아래 환경변수로 첫 운영자와 프론트 콘솔 키를 넣는다. 값이 비면 그 항목을 건너뛴다(로컬과 CI). 배포 환경의 값은 SSM Parameter Store에서 오고 등록 절차는 `deploy/README.md`다.

| 환경변수 | 용도 |
| --- | --- |
| `OPERATOR_EMAIL` | 첫 운영자 이메일 |
| `OPERATOR_PASSWORD` | 첫 운영자 비밀번호. UTF-8로 72바이트 이하 |
| `FRONTEND_API_KEY` | 프론트 콘솔 키 원문. `me_live_`나 `me_test_` 뒤에 영문 대소문자와 숫자 32자 |
| `FRONTEND_ORGANIZATION_ID` | 콘솔 키가 속할 도입사 id |

- 아래 경우는 아무것도 쓰지 않고 기동이 실패한다.
  - `OPERATOR_EMAIL`과 `OPERATOR_PASSWORD` 가운데 하나만 있거나, 비밀번호가 72바이트를 넘는다.
  - `FRONTEND_API_KEY` 형식이 틀렸거나, `FRONTEND_ORGANIZATION_ID`가 비었거나 UUID가 아니거나 없는 도입사다.
  - 그 키가 이미 다른 도입사의 키로 들어 있다.
- 운영자는 이메일(대소문자 무시)로 찾아 없으면 operator로 만든다. 있으면 비밀번호가 바뀌었을 때만 해시를 갱신하고 역할은 바꾸지 않는다.
- 콘솔 키는 해시로 찾아 없을 때만 admin 스코프로 넣는다. 폐기했거나 만료된 키는 그대로 두고 되살리지 않는다.
- 아래 경우는 기동하되 WARN 로그를 남긴다: 이메일이 operator가 아닌 계정의 것이다, 콘솔 키가 폐기됐거나 만료됐다, 콘솔 키의 도입사가 활성 상태가 아니다.

콘솔 키 원문은 아래 스크립트로 만든다. DB에는 쓰지 않는다.

```bash
cd backend
scripts/issue-api-key.sh        # live 키. test 키는 인자로 test를 준다
```

- 원문을 `FRONTEND_API_KEY`에 넣는다. 프론트는 이 키를 쓰지 않고, 배포 compose도 이 값을 넘기지 않는다.

### 배포 환경의 운영 키 발급

브리지, 데모 CLI, k6 키는 그 키를 쓸 도입사의 계정으로 로그인해 발급한다. 전체 관리(`admin`) 권한이 있는 계정이어야 한다. 운영자 계정은 도입사에 소속될 수 없어 도입사의 키를 발급하지 못한다.

```bash
BASE=https://<호스트>
EMAIL=<도입사 계정 이메일>

# 1. 로그인한다. 비밀번호는 화면에 보이지 않게 받고, 응답의 token을 세션 토큰으로 둔다
read -rsp '비밀번호: ' PASSWORD && echo
SESSION=$(printf '%s' "$PASSWORD" \
  | jq -n --arg email "$EMAIL" --rawfile password /dev/stdin \
      '{email: $email, password: $password}' \
  | curl -s $BASE/v1/sessions -H 'Content-Type: application/json' --data @- \
  | jq -r .token)
unset PASSWORD

# 세션 토큰을 명령 인자 대신 헤더 파일로 싣는다
api() {
  curl -s -H @<(printf 'Authorization: Bearer %s\n' "$SESSION") \
    -H 'Content-Type: application/json' "$@"
}

# 2. 세션의 도입사를 확인한다. 소속이 여럿이면 대상 도입사로 바꾼다
api $BASE/v1/sessions/current
api -X PUT $BASE/v1/sessions/current/organization -d '{"organization_id":"<도입사 id>"}'

# 3. 키를 발급한다. 응답의 secret이 원문이다
api $BASE/v1/api-keys -d '{"label":"<용도>","mode":"live","scopes":["ingest","read"]}'

# 4. 로그아웃한다
api -X DELETE $BASE/v1/sessions/current
unset SESSION
```

- jq 1.6 이상이 필요하다. zsh에서는 1의 `read`를 `read -rs '?비밀번호: ' PASSWORD`로 바꾼다.
- `SESSION`이 `null`이면 로그인에 실패한 것이다.
- 실제 환경이 잠긴 도입사는 3이 403 `live_environment_locked`다. 테스트 환경 키는 3에 `-H 'X-MeterEngine-Environment: test'`를 붙이고 `mode`를 `test`로 보내 발급한다. 테스트 환경 키에는 분당 요청 상한이 걸린다("요금과 결제 연동").

### operator가 하나도 남지 않았을 때

- `OPERATOR_EMAIL`을 아직 계정이 없는 새 주소로 바꾸고 다시 배포한다. 부트스트랩이 새 operator를 만든다.
- 기존 주소로는 되돌릴 수 없다. 부트스트랩은 있는 계정의 역할을 바꾸지 않는다.

## API 문서

- 계약의 정본은 `openapi.yaml`이다. 컨트롤러와 DTO에서 생성하므로 손으로 고치지 않는다.
- 앱을 띄우면 같은 문서를 `/scalar`(UI), `/v3/api-docs`(JSON), `/v3/api-docs.yaml`에서 볼 수 있다.
- 파라미터, 응답 스키마, 오류 코드는 `openapi.yaml`을 본다.
- 모든 `/v1` 응답에 `X-Request-ID` 헤더가 붙는다. 요청 감사 행의 `detail.request_id`와 같은 값이다. 이벤트 수집 요청과, 로그인과 가입이 아닌 요청의 주체 없는 401과 429는 감사 행을 남기지 않고 `http.server.requests` 지표와 요청 로그로만 센다.
- 로그인, 가입 신청, 인증 메일 다시 보내기와 이메일 인증, 초대 확인과 수락을 뺀 모든 오퍼레이션이 Bearer 인증(`bearerAuth`)을 요구한다.
- 핸들러마다 `global.security`의 접근 어노테이션(`@ReadAccess`, `@IngestAccess`, `@AdminAccess`, `@MemberAccess`, `@OperatorAccess`, `@PublicAccess`) 가운데 하나를 단다. 빠지면 `ApiAccessCoverageTest`가 실패한다.

### 오류 응답

- 오류는 5xx를 포함해 형식 하나로 나간다. 스키마는 `openapi.yaml`의 `ErrorResponse`다.

```json
{
  "code": "validation_error",
  "message": "요청 값이 올바르지 않습니다",
  "errors": [{ "field": "transaction_id", "message": "공백일 수 없습니다" }]
}
```

- `code`가 기계 판독용이다. 오류별 처리는 이 값으로 분기한다.
- `message`는 code마다 하나인 한국어 문구다. 예고 없이 바뀌므로 분기에 쓰지 않는다.
- `errors`는 400에만 실리고 비면 나가지 않는다. `field`는 도입사가 보낸 이름이다.
- 인증, 권한, 한도 오류도 같은 형식이다.
  - 401 `authentication_required`: Authorization 헤더가 없다. `invalid_credentials`: 키나 토큰의 형식이 틀렸거나, 모르는 값이거나, 폐기 또는 만료됐다. 로그인 실패도 같다. 401에는 `WWW-Authenticate: Bearer`가 붙는다.
  - 403 `permission_denied`: 키의 스코프나 계정의 역할 밖이거나, 도입사가 없는 세션의 도입사 범위 요청이거나, 소속이 아닌 도입사로 전환하려 했다. `organization_not_active`: 도입사가 pending, rejected, suspended다. `live_environment_locked`: 실제 환경이 잠긴 도입사의 세션 요청이 `X-MeterEngine-Environment: test`가 아니다. `email_not_verified`: 이메일 인증을 켰는데 로그인한 계정이 아직 인증하지 않았다. 비밀번호가 맞을 때만 준다. `consent_required`: 로그인 세션의 사용자가 필수 안내에 동의하지 않았다. 동의 전에는 `GET /v1/sessions/current`, `DELETE /v1/sessions/current`, `POST /v1/sessions/current/consents`만 된다. 관리자나 운영자가 만든 계정은 이 동의 요청에 `new_password`를 실어 처음 받은 비밀번호를 바꾸고, 그때 다른 세션은 끝난다.
  - 429 `rate_limit_exceeded`: API 키의 분당 요청 한도를 넘었다. `Retry-After` 헤더의 초만큼 기다린 뒤 다시 보낸다.
- 한도는 키마다 인스턴스별로 센다. 발급 시 `rate_limit_per_minute`를 양수로 지정하고, 생략하거나 null이면 무제한이다. 테스트 환경 키는 이 값과 플랫폼 상한(`API_KEY_TEST_RATE_LIMIT_PER_MINUTE`, 기본 300) 가운데 작은 쪽을 쓴다. 로그인 세션은 세지 않는다.
- code 값의 정본은 `ErrorCode` enum이고 목록은 `openapi.yaml`이 낸다.
- 오류를 더하거나 고칠 때 따르는 규칙은 `docs/contributing/error-handling.md`에 있다.

## 구조

단일 Gradle 모듈이다. `com.meterengine` 아래에 도메인 패키지를 두고, 도메인 안의 계층은 `ClassNamingConventionTest.java`의 패키지 규칙이 검사한다.

| 패키지 | 내용 | 경로 |
| --- | --- | --- |
| `event` | 사용량 이벤트 수집과 조회, 기동 시 수집 경로 예열 | `/v1/events` |
| `metric` | 미터 등록, 수정, 보관과 복원, 조회, 고객별 월 사용량 집계(속성 값 조합별로 나눔) | `/v1/billable-metrics`, `/v1/usage` |
| `pricing` | 단가 등록(같은 조합이면 덮어쓰기)과 보관, 복원, 미터별 가격 목록 | `/v1/billable-metrics/{code}/price-rates`, `/v1/billable-metric-prices` |
| `invoice` | 청구 예정액 조회(속성 값 조합별 사용량에 같은 조합의 단가를 곱함), 인보이스 일괄 확정(집계 마감 시각까지 받은 이벤트로, 고객마다 따로 커밋하고 청구 메일을 남김), 확정 인보이스 목록 조회(금액 구성과 라인 포함), 매일 04:00 KST 자동 확정(확정 시각이 지난 달의 끝나지 않은 고객과 달을 환경 범위마다 시도하고, 단가 없는 사용량이 있으면 보류하며(0원이면 보류하지 않고 끝냄), 고객과 달마다 시도 결과를 남김. 실패는 다음 날 04:00에 실패한 고객의 사용량만 다시 집계해 시도하고 보류는 수동 확정으로 끝냄) | `/v1/invoices`, `/v1/invoices/draft` |
| `invoiceview` | 고객 인보이스 링크 발급, 조회와 폐기, 별도 허용한 링크의 실패 결제 재시도 | `/v1/invoices/{id}/view-links`, `/v1/public/invoice-links/lookup`, `/v1/public/invoice-links/payment-retries` |
| `customer` | 고객 등록, 수정, 보관과 복원, 조회 | `/v1/customers` |
| `payment` | 도입사별 토스 키, 카드 등록, 승인과 취소, 결과 확정, 재시도와 대사 | `/v1/invoices/{id}/payment-attempts` |
| `webhook`, `notification` | 서명된 아웃박스 통보, 발송 이력과 제외 사용량 정기 통보 | `/v1/webhook-endpoints`, `/v1/unbilled-events` |
| `dashboard` | 도입사 과금과 수납, 전체 월의 미해결 결제, 최근 석 달 금액 추이와 날짜별 이벤트 수, 운영자 상태 조회 | `/v1/dashboard`, `/v1/dashboard/insights`, `/v1/operations` |
| `mail` | 보낼 메일 기록과 메일 발송 포트(`EmailSender`, 로그와 SES 구현). 남긴 메일의 본문과 받는 주소는 고치지 않는다 | 없음 |
| `organization` | 현재 도입사 조회, 도입사 목록과 상태 변경(정지, 재개), 실제 환경 잠금 | `/v1/organization`, `/v1/organizations` |
| `liveenvironment` | 실제 환경 이용 신청과 운영자 검토, 국세청 사업자 상태조회 포트(`BusinessRegistrationLookup`, 실제 호출과 조회하지 않는 구현), 승인 뒤 상점아이디 확인 | `/v1/organization/live-environment-applications`, `/v1/live-environment-applications` |
| `apikey` | API 키 발급, 폐기, 교체와 키 검증 | `/v1/api-keys` |
| `account` | 로그인 세션과 도입사 전환, 가입과 동의, 가입 이메일 인증과 캡차, 사용자 목록과 역할 변경, 기동 시 부트스트랩 | `/v1/sessions`, `/v1/signups`, `/v1/email-verifications`, `/v1/email-verification-confirmations`, `/v1/user-accounts` |
| `audit` | 핵심 동작과 `/v1` 요청의 감사 기록, 도입사와 운영자의 감사 기록 조회. 이벤트 수집 요청은 제외하며 남긴 행은 고치지 않는다. 단가 행(`price_rate`)의 target_id는 단가 버전 id이고 미터 code는 detail의 `billable_metric_code`에 있다. 버전 단가 전에 남은 행은 target_id가 미터 code다 | `/v1/audit-logs`, `/v1/operations/audit-logs` |
| `global.security` | 인증 필터, 접근 어노테이션, `@CurrentOrganizationId`, 레이트리밋, 요청 로그 | 없음 |
| `scheduling` | 예약 작업 실행 기록과 실행기. 예약 작업은 `@Scheduled(cron = ..., zone = "Asia/Seoul")` 메서드에서 `ScheduledJobRunService.run(작업 이름, 슬롯 시각(지금을 분 단위로 자른 값처럼 인스턴스마다 같은 값), 작업)`을 불러, 인스턴스가 여럿이어도 같은 슬롯을 한 번만 돌린다 | 없음 |
| `global.error` | 오류 계약과 예외 핸들러 | 없음 |
| `global.config` | OpenAPI, 시계, 인자 리졸버 등록 | 없음 |
| `global.crypto` | 비밀값 암호화 변환기와 키 설정, 로그에 남길 비밀값 가림 | 없음 |
| `global.metrics` | DB 왕복 시간 지표(`meterengine.db.operation`, operation과 table 태그). API 키, 도입사, 환경 조회는 인증 단계에서, 고객 조회와 이벤트 삽입과 커밋은 단건 수집에서 잰다 | 없음 |

- 루트(`com.meterengine`)에는 부트스트랩(`MeterEngineApplication`)만 둔다. 도메인에 속하지 않는 설정은 `global.config`에 둔다.
- 다른 패키지가 쓰는 것만 public으로 열고 나머지는 package-private을 유지한다. 경계는 코드 리뷰로 지킨다.
- `customer`가 아래층이고 `event`, `metric`, `invoice`가 그것을 쓴다. 역방향은 고객 삭제가 이벤트와 결제 기록 유무를 묻는 `customer` -> `event`, `customer` -> `payment`다. 미터 수정과 삭제는 이벤트 유무를 `event`에, 삭제는 단가 유무를 `pricing`에 묻는다(`metric` -> `event`, `metric` -> `pricing`). 결제 요청은 인보이스를 `invoice`에서 읽고, 토스 시크릿 키와 빌링키는 `global.crypto`로 암호화해 저장한다(`payment` -> `invoice`, `global.crypto`). 인보이스 확정은 도입사 이름을 `organization`에서 읽고 청구 메일을 `mail`에 남긴다(`invoice` -> `organization`, `invoice` -> `mail`). 자동 확정은 `scheduling`의 실행기로 돈다(`invoice` -> `scheduling`).
- 인증은 키와 세션 검증을 `apikey`, `account`에, 도입사 상태를 `organization`에 묻는다(`global.security` -> `apikey`, `account`, `organization`). 로그인, 가입, 사용자 목록, 부트스트랩은 도입사를 `organization`에서 읽거나 넣고, 부트스트랩은 콘솔 키를 `apikey`에 넣는다(`account` -> `organization`, `apikey`). 가입 인증 메일은 `mail`의 발송 포트로 보낸다(`account` -> `mail`). 소속 추가는 사용자를 확인한다(`organization` -> `account`).
- 웹훅 발송은 예약 작업 실행기를 쓰고 비밀값을 `global.crypto`로 풀며 엔드포인트 변경을 감사 기록에 남긴다(`webhook` -> `scheduling`, `global.crypto`, `audit`). 운영 현황은 도입사, 결제, 웹훅, 예약 작업 표를 SQL로 직접 센다. 결제 수는 live 결제만, 웹훅 실패 수는 test 환경 전송을 빼고 센다. 웹훅 전송 지표 `meterengine.webhook.delivery`는 `environment`(legacy, test, live) 태그를 붙인다.
- 이벤트 저장소를 ClickHouse로 옮기는 단계는 `event_store_transition` 표의 한 줄에 있다(0 전환 전, 1 이중 쓰기, 2 그림자 조회, 3 읽기 전환, 4 쓰기 중단). 서버는 읽은 지 5초가 지나면 다시 읽고(`EventStoreStageCache`), 읽은 단계의 번호를 지표 `meterengine.event.store.stage`로 낸다. 값을 바꾸는 데 배포나 재시작이 필요 없다.
  - 컨슈머는 `EventStore`로 `StagedEventStore`를 받는다. 단계 1에서는 같은 묶음을 PostgreSQL에 먼저, 이어서 ClickHouse에 넣는다. 넣은 것과 중복의 판정은 PostgreSQL을 따른다.
  - ClickHouse에 넣다 실패하면 던져서 PostgreSQL의 트랜잭션을 되돌리고 같은 묶음을 다시 읽는다. 두 저장소 모두 없는 것만 넣으므로 다시 넣어도 건수가 같다.
  - ClickHouse에서 이미 있는 이벤트를 찾을 때는 키를 나눠 보낸다(`TransactionKeyLookups`). ClickHouse가 HTTP 매개변수 하나를 부호화된 길이로 131,072자까지만 받기 때문이다. 한 번에 키 2,000개, transaction_id 목록 100,000자까지다.
  - 요청 안에서 바로 저장하는 경로(`EVENT_WRITE_PATH=direct`)는 PostgreSQL에만 쓴다.
- 이중 쓰기를 켜기 전에 쌓인 이벤트는 역할이 `backfill`인 서버가 ClickHouse로 옮긴다(`EventBackfill`). 이 역할은 `all`에 들지 않고, 옮긴 뒤 종료 코드 0으로 스스로 내려간다.
  - PostgreSQL의 `event`를 기본 키 차례로 `EVENT_BACKFILL_BATCH_SIZE`(기본 1000)건씩 읽어 `ClickHouseEventStore`로 넣고 `EVENT_BACKFILL_PAUSE`(기본 100ms)만큼 쉰다. 이미 있는 이벤트는 넣지 않는다.
  - 어디까지 옮겼는지는 `event_backfill` 표의 한 줄에 있다. 처음 시작한 시각(`received_end_at`)보다 앞에 받은 이벤트만 옮기고, 다시 돌리면 적어 둔 자리 다음부터 이어 간다.
  - 단계가 0이거나 단계를 바꾼 지 30초가 지나지 않았으면 던지고 시작하지 않는다. 서버는 0이 아닌 코드로 끝난다.
  - 속성은 PostgreSQL이 jsonb로 정리한 글자로 들어간다. 이중 쓰기가 넣은 글자와 키 차례와 띄어쓰기가 다를 수 있고, 값과 숫자의 자릿수는 같다.
- 단계 2에서는 사용량을 낼 때마다 같은 집계를 ClickHouse에서도 내어 견준다(`ShadowedMetricUsageStore`). 응답은 PostgreSQL의 값이고, ClickHouse 쪽이 느리거나 실패해도 값과 응답 시간은 달라지지 않는다.
  - 견주기는 응답 뒤에 일꾼 스레드가 한다(`BoundedShadowReadWorkers`). 서버마다 일꾼은 `METRIC_SHADOW_READ_WORKERS`(기본 2)개이고, 일꾼이 다 바쁘면 `METRIC_SHADOW_READ_WAITING_CAPACITY`(기본 200)건까지 줄을 세운다. 줄이 차면 그 조회는 견주지 않는다.
  - 처음 견줘 다르면 바로 다름으로 치지 않는다. 두 저장소에 묻는 때가 달라 그사이 저장된 이벤트만으로도 다를 수 있다. `METRIC_SHADOW_READ_RECHECK_DELAY`(기본 2초) 뒤에 두 저장소에 다시 묻되, 다름을 본 시각 전에 받은 이벤트만 집계하게 한다. 그때도 다르면 다름이다. 컨슈머가 그 시간보다 오래 밀려 있으면 저장이 덜 된 것도 다름으로 남는다.
  - 결과는 지표 `meterengine.metric.usage.shadow.read`에 `result` 태그로 쌓인다. `same` 같음, `different` 다른 줄이 있음(경고 로그에 앞의 10줄), `failed` ClickHouse 조회나 견주기가 실패함, `uncomputable` 범위를 넘는 숫자가 있거나 백분위의 소수가 48자리를 넘어 ClickHouse 구현이 계산하지 않음, `skipped` 일꾼의 줄이 차서 견주지 않음, `settled` 처음에는 달랐지만 다시 견주니 같음, `abandoned` 줄에서 기다리는 사이 단계가 바뀌어 견주지 않고 버림. 집계 함수 열 가지는 모두 계산한다.
  - 읽는 곳을 옮기려면 `different`, `failed`, `uncomputable`, `skipped`가 늘지 않는 구간이 있어야 한다.
  - 단계 2를 아는 서버가 모두 올라간 뒤에 값을 2로 바꾼다. 모르는 단계를 읽은 서버는 던진다.
- 단계 3에서는 사용량을 ClickHouse의 값으로 응답한다(`ReadCutoverMetricUsageStore`). 응답하는 쪽과 견주는 쪽만 맞바뀌고, 견주기는 단계 2와 같은 코드가 한다. 응답 뒤에 일꾼이 PostgreSQL에 물어 견주고 같은 지표에 쌓는다.
  - 단계 3에서는 견주기가 PostgreSQL에 밀릴 수 있다. ClickHouse의 응답이 빨라 조회가 PostgreSQL이 견줄 수 있는 것보다 빨리 온다. 단계 2로 되돌리면 줄에서 기다리던 것은 버린다(`abandoned`). 밀린 견주기가 다시 응답을 맡은 PostgreSQL을 누르지 않게 하려는 것이다.
  - 조회마다 단계를 다시 묻는다. 값을 2로 내리면 서버가 다시 읽는 5초 안에 PostgreSQL의 값으로 응답하는 쪽으로 돌아간다.
  - ClickHouse 구현이 계산하지 않는 조회(`uncomputable`의 경우)는 단계 3에서 오류로 응답한다. PostgreSQL의 값으로 대신 응답하지 않는다.
  - 단계 3을 아는 서버가 모두 올라간 뒤에 값을 3으로 바꾼다.
- 단계 4에서는 컨슈머가 이벤트를 ClickHouse에만 쓴다. 중복의 판정도 ClickHouse를 따르고, 그림자 조회와 아래의 매일 견주는 작업 셋은 멈춘다. 고객과 과금 미터와 가격과 청구는 그대로 PostgreSQL에 있다.
  - 단계 4를 아는 서버가 모두 올라간 뒤에 값을 4로 바꾼다. 되돌리는 단계가 아니다. 이 단계에서 받은 이벤트는 PostgreSQL에 없고, 값을 3으로 내려도 채워지지 않는다.
  - 요청 안에서 바로 저장하는 경로(`EVENT_WRITE_PATH=direct`)는 단계를 보지 않고 PostgreSQL에만 쓴다. 단계 3부터는 화면과 청구에 나오지 않으므로 이 경로와 함께 쓰지 않는다.
- 단계 1에서 3까지는 두 저장소의 이벤트 수를 매일 04:30 KST에 견준다(`EventCountReconciliationScheduler`, 주기는 `meterengine.event.count-reconciliation-cron`). 받은 시각이 실행 5분 전까지인 이벤트를 도입사의 환경마다 세고, 다른 곳 없이 끝난 회차가 견준 끝에서 이어 간다(그런 회차가 없으면 처음부터). 수가 다른 곳은 경고 로그에 남고 실행 기록(`scheduled_job_run`, 작업 이름 `event_count_reconciliation`)의 실패 건수로 센다. 운영 현황과 경보에는 올리지 않는다.
- 같은 단계에서 두 저장소의 사용량도 매일 04:40 KST에 견준다(`UsageReconciliationScheduler`, 주기는 `meterengine.metric.usage-reconciliation-cron`). 과금 미터마다 이번 달과 지난달의 사용량을 두 저장소에서 각각 내어 줄(고객 전체, 고객의 속성 값 조합) 단위로 견준다. 견주는 방법은 그림자 조회와 같다(`UsageComparison`, 십진수 글자).
  - 받은 시각이 실행 5분 전까지인 이벤트만 넣는다. 집계 마감 시각이 지난 달은 마감 시각 전에 받은 것만 넣어 청구가 쓰는 사용량과 같은 것을 견준다.
  - 실행 기록(`scheduled_job_run`, 작업 이름 `usage_reconciliation`)의 처리 건수는 같은 것, 건너뜀은 ClickHouse 구현이 계산하지 않은 것, 실패는 다른 줄이 있거나 조회가 실패한 것이다. 단위는 과금 미터와 달의 쌍이다. 다른 줄은 경고 로그에 앞의 10줄이 남는다.
  - 그림자 조회는 조회가 들어온 과금 미터만 견주고, 이 작업은 조회가 없던 과금 미터까지 모두 견준다. 운영 현황과 경보에는 올리지 않는다.
- 같은 단계에서 두 저장소의 사용량으로 낸 청구 예정액도 매일 04:50 KST에 견준다(`ChargeReconciliationScheduler`, 주기는 `meterengine.pricing.charge-reconciliation-cron`). 활성 도입사의 범위(환경 구분 이전의 범위 하나와 환경마다)마다 이번 달과 지난달의 청구 예정액을 PostgreSQL의 사용량과 ClickHouse의 사용량으로 각각 계산해 고객별 금액을 견준다. 한쪽 결과에 없는 고객은 0원으로 본다.
  - 계산은 청구서 미리 보기와 같은 길을 지난다(`BillableMetricUsageService.aggregate` 뒤 `ChargeService.calculate`). 사용량은 그림자 조회를 거치지 않고 저장소 하나씩에서 낸다(`UsageByStore`).
  - 받은 시각의 끝은 사용량을 견주는 작업과 같다(실행 5분 전과 집계 마감 시각 가운데 이른 쪽).
  - 실행 기록(작업 이름 `charge_reconciliation`)의 처리 건수는 금액이 모두 같은 범위, 건너뜀은 ClickHouse 구현이 사용량을 계산하지 않은 범위, 실패는 금액이 다른 고객이 있거나 계산이 실패한 범위다. 단위는 범위와 달의 쌍이다. 다른 고객은 경고 로그에 앞의 10곳이 남는다.
- 중복 확인 창(`DuplicateWindow`)은 저장한 이벤트의 번호를 정한 시간만큼 Redis에 기억해 다시 온 번호를 저장 전에 가려내는 것이다. `EVENT_DUPLICATE_WINDOW_SIZE`(예: `1h`)를 주면 켜진다. 비워 두면(기본값) 창을 두지 않고 Redis에 붙지 않는다.
  - 컨슈머는 묶음의 번호를 먼저 창에 묻는다. 창이 기억한 번호는 저장소에 묻지 않고 중복으로 센다. 나머지는 지금처럼 저장소가 가린다.
  - 저장한 번호는 커밋한 뒤에 창에 기억한다. 커밋 전에 기억하면 커밋이 실패했을 때 저장하지 않은 번호가 창에 남아, 다시 읽은 이벤트를 중복으로 버린다.
  - 창이 답하지 않으면 컨슈머는 저장하지 않고 던져 같은 묶음을 다시 읽는다. Redis가 멈춘 동안 이벤트는 Kafka에 남는다.
  - 창이 가려낸 중복과 놓친 중복은 `meterengine.event.duplicate.window`(`result`는 `caught`, `missed`)로 센다. 놓친 것은 저장소가 이미 있다고 했거나 같은 묶음에 두 번 든 번호다. 창을 두지 않으면 중복이 모두 `missed`로 세어진다. 합계는 지금처럼 `meterengine.event.consume`의 `result=duplicate`다.
  - Redis 구현(`RedisDuplicateWindow`)은 번호 하나를 키 `dup:<도입사>:<환경>:<transaction_id>` 하나로 두고 만료 시간을 창의 크기로 건다. Redis는 `RedisGateway`로만 부르고 주소는 `REDIS_URL`이다. 답이 3초 안에 오지 않으면 실패로 던진다.

### 웹훅

- 엔드포인트는 도입사의 환경마다 10개까지 등록한다. 서명 비밀값(`whsec_`)은 등록 응답에만 나온다.
- 통보는 Standard Webhooks 서명을 쓰고, 수신 측은 중복과 순서 변경을 전제로 받는다. 시험 통보의 202는 발송 대기 등록이며 전달 완료가 아니다.
- 통보는 `webhook-id`, `webhook-timestamp`, `webhook-signature` 헤더와 `User-Agent: MeterEngine-Webhooks/1.0`을 싣는다. 수신 측 방화벽의 허용 목록에는 이 User-Agent를 쓴다.
- 발송 작업은 30초마다 돌고 한 번에 최대 100건, 15초까지 보낸다. 시도마다 전송을 2분 선점한다.
- 전송은 한 건씩 차례로 보낸다. 한 건을 최대 15초까지 기다리므로 응답하지 않는 수신 주소 하나가 실행 하나를 다 쓸 수 있다. 실행 안에서는 도입사 환경마다 돌아가며 꺼내, 한 도입사에 쌓인 전송이 다른 도입사의 통보를 계속 밀어내지 않게 한다.
- 연결 거절, TLS 실패, 발송 중 내부 오류는 모두 실패 사유 `connection_error` 하나로 남는다. 원인은 백엔드 로그의 `Webhook <webhook-id> could not be sent` 줄로 가른다.
- 실패하면 1분, 5분, 30분, 2시간, 8시간 뒤 다시 보내 모두 6번 시도한다. 성공(2xx), 6번 소진, 막힌 주소(`blocked_address`), 발송을 끄거나 지운 엔드포인트(`endpoint_disabled`)에서 끝난다.
- 실패로 끝난 전송은 수동 재시도(`POST /v1/webhook-endpoints/{id}/deliveries/{delivery_id}/retries`)로 같은 `webhook-id`를 다시 보낸다.

### 마이그레이션

- 파일은 `src/main/resources/db/migration/`에 있고 기동 때 자동 적용된다.
- 로컬 계정과 키는 `src/main/resources/db/local/R__local_credentials.sql`, 데모 도입사의 고객, 미터, 가격은 같은 폴더의 `R__local_seed.sql`이 넣는다. 이 로케이션은 `local` 프로파일(`application-local.properties`)에서만 읽는다. 시드는 데모 도입사의 테스트 환경에 들어간다.
- 반복 마이그레이션(`R__`)은 파일 내용이 바뀌면 다시 적용된다.
- `db/migration/R__seed.sql`은 내용이 없다. 예전 시드를 적용한 DB는 이 이름이 없으면 Flyway 검증에서 기동이 멈춘다. 지우려면 그 DB마다 `flyway repair`로 이력을 먼저 정리한다.
- `create_webhook_tables` 마이그레이션은 `webhook_event`와 `webhook_delivery_attempt`의 UPDATE, DELETE, TRUNCATE를 트리거로 막는다. 통보와 시도 기록은 고치거나 지우지 않는다.
- `create_event_rejections` 마이그레이션은 `event_rejection`의 UPDATE, DELETE, TRUNCATE를 트리거로 막는다. 수집 거절 기록도 다른 기록 표처럼 보존 기간 없이 지우지 않는다.
- `create_invoice_finalization_attempt_table` 마이그레이션은 자동 확정의 시도 기록(`invoice_finalization_attempt`)과 다 훑은 달 표시(`invoice_finalization_month`)의 UPDATE, DELETE, TRUNCATE를 트리거로 막는다. 둘 다 인보이스처럼 환경 범위마다 따로 쌓는다.
- 이미 적용된 `V__` 파일은 주석만 고쳐도 체크섬이 바뀌어 그 DB의 기동이 실패한다. 아래 "문제 해결" 참조.
- V41은 기존 인보이스에도 고유한 표시 번호를 부여하고, 조회 링크의 토큰 해시, 만료와 폐기, 발급 당시 결제 모드를 저장한다. 공개 조회 감사는 토큰 대신 링크 ID를 행위자로 남긴다.
- V44는 링크의 고객 결제 재시도 권한을 추가한다. 기존 링크와 옵션을 생략한 새 링크는 모두 조회만 허용한다.
- V27은 사용자 소속과 초대에 권한을 저장한다. 기존 소속과 미수락 초대는 관리 권한을 보존하며, 새 API 요청에서 권한을 생략하면 조회만 허용한다.
- V53은 확정 라인에 그때의 미터 이름(`billable_metric_name`)을 남긴다. 미터 이름을 바꿔도 확정한 인보이스와 고객용 공개 청구서의 항목명은 그대로다. V53 전에 확정한 라인은 이름이 비어 있어 공개 청구서가 미터 코드로 보인다.
- V54는 인보이스에 확정이 읽은 이벤트의 받은 시각 상한(`cutoff_at`)을 남긴다. V54 전에 확정한 인보이스는 그때 확정이 읽은 범위로 채운다. 2026-10-30 15:09:28 KST 운영 배포 전 확정은 확정 시각, 그 뒤 확정은 확정 시각과 그 달 마감 중 이른 쪽이다. 그 배포 구간에 지난 달을 확정했고 마감 뒤 받은 이벤트가 있는 행이 있으면 V54가 멈춘다.
- V56은 `user_account.email_verified_at`을 더하고 이미 있던 계정을 만든 시각에 인증한 것으로 채운다. 이 열의 DB 기본값은 `now()`라 SQL로 넣는 계정은 인증된 것으로 들어간다. 앱은 인증을 켰을 때의 가입만 NULL로 넣는다.
- V57은 `organization.live_environment_opened_at`을 더한다. 이미 active이거나 suspended인 도입사는 실제 환경이 열린 것으로 채우고, pending이던 도입사는 active로 바꾸되 실제 환경을 잠근다. rejected는 상태를 그대로 둔다. 이 열의 DB 기본값은 `now()`라 SQL로 넣는 도입사는 열린 것으로 들어간다. 앱은 가입만 NULL로 넣는다.
  - V57을 처음 싣는 배포를 시작할 때 pending 도입사가 있으면, 롤링이 끝나기 전 옛 서버가 그 도입사에 실제 환경 키를 발급할 수 있다. API 키 인증은 잠금을 보지 않아 그 키는 배포 뒤에도 통한다. 배포 직전에 첫 쿼리로 pending 도입사 수를 보고, 0이 아니었으면 배포가 끝난 뒤 둘째 쿼리에 나온 키를 폐기한다.

    ```sql
    SELECT count(*) AS pending_organizations FROM organization WHERE status = 'pending';

    SELECT k.id AS api_key_id, k.organization_id, k.created_at
    FROM api_key k
    JOIN organization o ON o.id = k.organization_id
    WHERE o.live_environment_opened_at IS NULL
      AND k.mode = 'live'
      AND k.revoked_at IS NULL
    ORDER BY k.created_at;
    ```

- V58은 실제 환경 이용 신청(`live_environment_application`)을 만든다. 도입사마다 검토 대기(`pending`) 신청은 하나만 둔다.
- V59는 `auth_request_rate_limit`의 범위에 실제 환경 이용 신청(`live_environment_application`)을 더한다.
- V61은 event에 `(organization_id, environment_scope_id, occurred_at)` 인덱스를 더한다. CONCURRENTLY 없이 만들어 만드는 동안 event 쓰기가 기다린다. 프로덕션과 같은 DB 사양에서 52만 행에 4초였다.
- V45는 도입사마다 test, live 업무 환경을 만들고 기존 키, 고객, 이벤트와 감사 기록은 환경 없는 기존 데이터 범위로 둔다. 고객 `external_id` 고유 인덱스와 이벤트 기본키를 환경 범위로 바꾼다.

## 요금과 결제 연동

- 단가는 월 단위 이력이며 종료 월은 포함하지 않는다. 고객 단가가 도입사 공통 단가보다 우선한다. 모델은 `per_unit`, `graduated`, `volume`이다.
- 기본료와 최소 사용료는 음수 합을 0으로 자른 뒤 유효 사용량이 있는 고객에게만 적용한다. 최소 사용료는 사용료와 비교하고 기본료는 별도로 더한다. 각 라인에서 10원 미만을 절사한다.
- 확정 라인은 `line_type`, `tier_index`로 구간, 기본료와 최소 과금 조정 근거를 보존한다. 단가 이력 마이그레이션 뒤에는 구형 PK와 시드로 되돌리지 않고 후속 마이그레이션으로 복구한다.
- 고객과 미터 등록의 `Idempotency-Key`는 1~255자 문자열이다. 같은 키의 같은 본문은 최초 응답을 상태 코드까지 다시 돌려주고 `Idempotency-Replayed: true`를 붙이며, 다른 본문은 409 `idempotency_conflict`다. 최초 응답(고객은 이름과 billing_email 포함)을 `idempotent_request`에 기한 없이 보관하고 지우는 작업은 없다.
- 고객 `external_id`는 도입사의 업무 환경 범위(기존 데이터, test, live) 안에서 고유하다. 같은 범위에서 같은 ID를 다시 등록하면 기존 고객과 200을 반환한다. 배치는 `POST /v1/event-batches`로 최대 100건을 받고 원소별 저장, 중복, 거절을 응답한다.
- 키 발급 시 `rate_limit_per_minute`를 양수로 지정하거나 null로 비워 무제한으로 둘 수 있다. 유한 한도는 인스턴스별로 적용하고 초과 시 429와 `Retry-After`를 반환한다. 테스트 환경 키는 넣은 값과 플랫폼 상한(`API_KEY_TEST_RATE_LIMIT_PER_MINUTE`, 기본 분당 300) 가운데 작은 쪽을 쓰고, 비워도 상한이 걸린다. 서버마다 따로 세므로 서버가 N대면 키 하나가 분당 N배까지 지나간다. 환경 없는 옛 키는 접두사가 test여도 상한을 받지 않는다.
- `read` 키로 고객, 요금, 사용량, 인보이스와 결제 상태, 마스킹된 결제 설정, 통보 내역과 대시보드를 조회할 수 있다. 키 발급과 폐기, 키와 사용자 목록, 감사 기록 조회, 전체 운영 조회는 로그인 세션 전용이고 역할을 따른다.
- 인보이스 조회 링크는 `admin` 권한으로 발급과 폐기하고 `read`로 목록을 조회한다. 기본 30일, 최대 90일이며 원문 토큰은 발급 때만 나온다. 고객에게 `/invoice-links#<token>`을 전달하고 공개 조회 API에는 본문으로 보낸다. 링크를 가진 사람이 조회할 수 있다.
- `allow_payment_retry=true`로 발급하면 링크를 가진 사람이 등록 카드로 실패 결제를 다시 시도할 수 있다. 자동 재시도의 24시간 간격은 기다리지 않지만 실패 코드, 카드 갱신과 시도 상한은 공유한다. 최초 청구, 진행 중, 승인과 취소된 결제는 대상이 아니다. API 키로 이런 링크를 발급하면 키의 모드가 지금 결제 모드와 같아야 하고, 다르면 409 `payment_mode_mismatch`다.
- 고객 재시도는 조회 응답의 `payment_retry.version`을 보낸다. 같은 실패 버전의 재전송과 자동/관리자 재시도 경합은 새 승인을 중복 생성하지 않는다. 결제 승인 중 링크가 만료되거나 폐기돼도 수락한 요청의 결과는 반환하며, 이후 새 조회와 재시도는 차단한다.
- 없거나 만료, 폐기된 링크와 비활성 도입사의 링크는 같은 404다. 과거 확정 금액과 발급 당시 결제 모드의 현재 납부/취소를 조회하며, 취소액은 재청구 대기액에 넣지 않는다. 고객 보관 후에도 과거 인보이스 조회는 유지한다.
- `invoice_number`는 `ME-청구월-고유번호` 형식이며 세금계산서나 영수증 번호가 아니다. 인보이스 목록과 상세, 공개 조회에서 같은 값을 쓴다.

| 설정 | 기본값과 용도 |
| --- | --- |
| `payment.retry-max-attempts`, `payment.retry-interval` | 3회, 24시간 |
| `payment.confirmation-delay`, `payment.not-found-failure-delay` | 2분, 10분. 결과가 불명확한 시도는 재조회한다 |
| `payment.reconciliation-lag` | 10분 |
| `meterengine.notification.unbilled-usage-cron` | 매일 04:00 KST에 미청구 사용량을 검사한다. `UNBILLED_USAGE_REPORT_CRON`으로 변경 가능 |
| `meterengine.notification.unbilled-usage-delivery-time` | 09:00(KST). 검사한 날 이 시각부터 통보 웹훅을 보내고, 이미 지났으면 바로 보낸다. `UNBILLED_USAGE_DELIVERY_TIME`으로 변경 가능 |

- 토스 키와 빌링키를 암호화하는 `CRYPTO_ENCRYPTION_KEY`와 사설망 웹훅 허용은 [설정](#설정)에 있다.
- 예약 작업은 결제 결과 확인 1분, 재시도 10분, 대사 매일 04:00 KST다. 인보이스 자동 확정은 켜면 매일 04:00 KST다. 웹훅 발송 주기와 재전송은 [웹훅](#웹훅)에 있다. `meterengine.scheduling.enabled=false`로 전체를 끈다.
- 대사는 보통 직전 하루를 맞춘다. 실패하거나 항목이 실패했거나 빠진 날이 있으면 마지막으로 실패 없이 끝난 대사 슬롯부터 이어서 맞추고(그런 슬롯이 없으면 가장 이른 대사 실행의 창부터), 최대 7일 전까지 본다. 같은 불일치는 다시 돌려도 한 줄만 남는다.
- 부분과 전액 취소는 `Idempotency-Key` UUID를 반복 요청에 유지한다. 같은 키의 같은 요청은 그 취소를 지금 상태로 반환하고 다른 내용이면 409 `payment_cancellation_idempotency_conflict`다. 고객과 미터 등록의 키와 달리 UUID만 받고 `Idempotency-Replayed` 헤더를 붙이지 않는다.
- 결제 결과가 미확인인 상태를 실패로 단정하지 않는다. 7일을 넘긴 불확실한 이전 주문은 새 주문으로 자동 청구하지 않는다.
- 인보이스 메일은 저장 기록과 실제 발송을 구분한다. 전자세금계산서 발행은 구현 범위에 포함하지 않는다.

## 문제 해결

| 증상 | 원인 | 조치 |
| --- | --- | --- |
| 기동이 Flyway 체크섬 불일치로 실패한다 | 이미 적용된 `V__` 파일을 고쳤다 | 로컬은 볼륨을 지우고 다시 만든다 (아래 명령). 배포 DB는 `deploy/README.md` |
| 기동이 스키마 검증에서 실패한다 | 엔티티와 실제 테이블이 어긋났다 | 마이그레이션을 더하거나 엔티티를 맞춘다 |
| `./gradlew build`가 컨테이너를 띄우지 못하고 실패한다 | Docker 데몬이 꺼져 있다 | Docker Desktop을 켠다 |
| 빌드가 포맷 검사에서 실패한다 | google-java-format 결과와 다르다 | `./gradlew spotlessApply` |
| 빌드가 이름 검사에서 실패한다 | Checkstyle의 케이스나 약어 규칙에 어긋난다 | `backend/build/reports/checkstyle/`의 보고서가 가리키는 이름을 고친다 |
| 요청이 401 `authentication_required`다 | Authorization 헤더를 싣지 않았다 | `Authorization: Bearer <키>`를 싣는다 (위 "실행") |
| 로컬 키로 보낸 요청이 401 `invalid_credentials`다 | `local` 프로파일 없이 띄워 로컬 키가 DB에 없다 | `./gradlew bootRun`으로 띄우거나 IDE 실행 설정에 `local` 프로파일을 지정한다 |
| 기동이 Flyway 검증에서 `not resolved locally`로 실패한다 | `local` 프로파일로 마이그레이션한 DB를 프로파일 없이 띄웠다 | `local` 프로파일을 지정한다 |
| 발급한 키나 세션이 401 `invalid_credentials`다 | 키를 폐기했거나, 교체 유예가 지났거나, 세션이 만료됐거나 로그아웃했다 | 새 키를 발급하거나 다시 로그인한다 |
| 요청이 403 `organization_not_active`다 | 키나 세션의 도입사가 정지나 거절 상태이거나, 가입 승인을 받던 때의 승인 전 상태다 | 정지나 승인 전이면 operator가 active로 바꾼다 (`PUT /v1/organizations/{id}/status`). 거절한 도입사는 되돌릴 수 없다 |
| 세션 요청이 403 `live_environment_locked`다 | 실제 환경이 잠긴 도입사인데 환경 헤더를 생략했거나 `live`를 보냈다 | `X-MeterEngine-Environment: test`를 싣는다. 실제 환경은 이용 신청을 operator가 승인하면 열린다 |
| 기동이 `OPERATOR_`나 `FRONTEND_`로 시작하는 오류로 실패한다 | 부트스트랩 환경변수가 규칙에 어긋난다 | 위 "부트스트랩"의 규칙대로 값을 고친다 |

```bash
# 로컬 DB를 비우고 다시 만든다 (레포 루트에서, 데이터가 사라진다)
docker compose down -v
docker compose up -d
```

- 서버 로그는 `./gradlew bootRun`을 띄운 터미널에 그대로 나온다. 요청마다 한 줄을 남기고 Authorization 값과 쿼리 문자열은 남기지 않는다.
- DB에 직접 붙을 때는 `docker exec -it meterengine-postgres psql -U meterengine -d meterengine`.
