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

| 경로 | 내용 |
| --- | --- |
| `compose.yml` | 측정 환경 정의 |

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

## 띄우기

```bash
docker compose -f measurements/local-baseline/compose.yml up -d --build
curl -s http://localhost:18080/actuator/health
```

## 지우기

```bash
docker compose -f measurements/local-baseline/compose.yml down -v
```

- `-v`가 측정 DB의 볼륨을 지운다. 넣은 이벤트가 모두 사라진다.
