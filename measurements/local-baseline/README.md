# local-baseline

노트북 한 대에서 지금 구조의 기준선을 재는 로컬 측정 환경이다. 저장소와 배포를 바꾸기 전과 후를 같은 조건에서 견주려고 쓴다.

- 팀 측정 환경(`test-storage`, `test-sjpark`)은 AWS에서 돈다. 이 환경의 수치는 그 수치와 직접 견주지 않는다. 같은 노트북에서 잰 값끼리만 견준다.
- 개발용 루트 `docker-compose.yml`과 compose 프로젝트 이름, 볼륨, 포트가 달라 개발 DB를 건드리지 않는다.
- 명령은 레포 루트에서 실행한다.

## 구성

| 서비스 | 이미지 | CPU | 메모리 | 호스트 포트 |
| --- | --- | --- | --- | --- |
| backend | `backend/Dockerfile`로 빌드 | 2 | 768m | 18080 |
| postgres | postgres:18 | 2 | 4g | 15432 |
| kafka | apache/kafka:4.3.1 | 2 | 2g | 없음 |

- backend는 `local` 프로파일, 수집 경로 `kafka`, 역할 `all`로 뜬다. 한 프로세스가 수집, 컨슈머, 조회를 모두 맡는다.
- 데이터는 `local` 프로파일의 시드(데모 도입사 테스트 환경의 과금 미터와 단가)에 k6가 만든 고객과 이벤트를 더한 것이다.

| 경로 | 내용 |
| --- | --- |
| `compose.yml` | 측정 환경 정의 |
| `k6/seed-events.js` | 이벤트를 여러 건 받기 API로 넣는다. 이벤트 모양은 `test-storage`의 것을 그대로 쓴다 |
| `k6/read-latency.js` | 조회 API를 한 번에 하나씩 보내 응답 시간을 잰다 |
| `scripts/seed.sh` | 이벤트를 넣고 컨슈머가 전부 저장할 때까지 기다린다 |
| `scripts/measure-reads.sh` | 조회 응답 시간을 잰다 |
| `scripts/target.sh` | 측정 대상의 주소와 키, 저장된 이벤트 수를 세는 방법 |

- 다른 환경을 잴 때는 그 환경의 대상 파일을 `TARGET`으로 준다. 클러스터는 [`cluster-baseline`](../cluster-baseline/README.md)에 있다.

## 팀 측정 환경과 다른 곳

| 구분 | 팀 측정 환경 | 이 환경 | 이유 |
| --- | --- | --- | --- |
| 장비 | m7g.large 앱 서버와 db.m7g.large | 노트북 한 대의 컨테이너 | 클라우드 계정 없이 잰다 |
| 앱 서버 한도 | 2 vCPU, 768m | CPU 2, 768m | 같게 맞춘다 |
| DB 한도 | 2 vCPU, 8GB | CPU 2, 4g | 뒤에 더할 저장소에도 같은 한도를 주려고 줄인다 |
| DB 설정 | 관리형 기본값 | `shared_buffers=1GB`, `effective_cache_size=2GB` | 이미지 기본값이 메모리 한도에 견주어 너무 작다 |
| 브로커 | 3대 | 1대, 복제 1 | 한 대로 충분한지를 재지 않는다 |
| 테스트 키 한도 | 분당 300건 | 분당 6,000,000건 | 한도가 부하와 측정을 막지 않게 한다 |
| 부하 발생기 | 별도 서버 | 같은 노트북 | 부하 발생기가 CPU를 나눠 쓴다 |

## 사전 준비

- Docker Desktop. 메모리를 12GB 이상 준다.
- k6.

## 띄우기

```bash
docker compose -f measurements/local-baseline/compose.yml up -d --build
curl -s http://localhost:18080/actuator/health
```

## 이벤트 넣기

```bash
measurements/local-baseline/scripts/seed.sh <실행 이름> <넣을 이벤트 수>
```

- 넣을 이벤트 수는 100의 배수다. 이벤트는 이번 달 첫날(KST)부터 지금까지 고르게 퍼진다.
- 고객 100명(`k6-customer-001`부터)이 없으면 만든다.
- 실행 이름이 같으면 `transaction_id`가 겹쳐 중복으로 버려진다. 실행마다 다른 이름을 준다.
- 끝나면 `저장된 이벤트 수`가 나온다. DB의 이벤트 수가 넣은 만큼 늘지 않으면 실패로 끝난다.

## 조회 재기

```bash
measurements/local-baseline/scripts/measure-reads.sh <실행 이름>
```

- 조회별 최소, 중앙값, p95, 최대와 실패 수가 나온다. 원본은 `k6/results/<실행 이름>-read-latency.json`에 남는다.
- 재기 전에 조회마다 두 번씩 먼저 보내고 그 값은 버린다.

| 환경변수 | 뜻 | 기본값 |
| --- | --- | --- |
| `READS` | 잴 조회. `usage`, `draft_invoices`, `usage_search`, `dashboard`, `events_page`를 쉼표로 잇는다 | `usage,draft_invoices` |
| `REPEATS` | 조회마다 재는 횟수 | 20 |
| `TIMEOUT_SECONDS` | 요청 하나를 기다리는 시간 | 300 |

- backend는 DB 쿼리 하나를 30초까지만 기다린다. 그보다 오래 걸리는 조회는 실패로 센다.

## 지우기

```bash
docker compose -f measurements/local-baseline/compose.yml down -v
```

- `-v`가 측정 DB의 볼륨을 지운다. 넣은 이벤트가 모두 사라진다.
