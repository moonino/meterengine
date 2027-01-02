# kubernetes

노트북 한 대의 kind 클러스터에 지금 시스템을 역할별로 올리는 구성이다. 팀의 AWS 배포([`deploy/README.md`](../README.md))와 따로 돌고, 그쪽 자원을 건드리지 않는다.

- 같은 backend 이미지를 역할(`METERENGINE_ROLE`)만 달리해 Deployment 셋으로 띄운다. 코드는 바꾸지 않는다.
- 새 판을 올릴 때 요청이 끊기지 않게 하는 것이 목적이다. 잰 값은 [`measurements/rolling-update/README.md`](../../measurements/rolling-update/README.md)에 있다.
- 명령은 레포 루트에서 실행한다.

## 구성

```
노트북 --28080--> [Traefik (Gateway)] --POST /v1/events, /v1/event-batches--> [Service ingest] --> ingest 파드 2 --> Kafka
                                       \--그 밖의 /v1--> [Service api] --> api 파드 2 <--> PostgreSQL
                                                         consumer 파드 1: Kafka를 읽어 PostgreSQL에 저장한다
```

| 대상 | 종류 | 수 | 한도 | 맡는 일 |
| --- | --- | --- | --- | --- |
| ingest | Deployment | 2 | CPU 2, 메모리 768Mi | 수집 API. 이벤트를 받아 Kafka에 발행한다 |
| api | Deployment | 2 | CPU 2, 메모리 768Mi | 관리 API, 조회, 예약 작업 |
| consumer | Deployment | 1 | CPU 2, 메모리 768Mi | Kafka를 읽어 저장한다. Service가 없다 |
| postgres | StatefulSet | 1 | CPU 2, 메모리 3Gi | 볼륨 20Gi |
| kafka | StatefulSet | 3 | CPU 2, 메모리 1280Mi | 브로커 3대, 복제 3, 브로커마다 볼륨 20Gi |
| clickhouse | ClickHouseInstallation | 1 | CPU 2, 메모리 3Gi | ClickHouse 26.8 한 대, 볼륨 20Gi. 전환 단계가 1 이상이면 consumer가 이벤트를 여기에도 쓴다 |
| redis | Redis | 1 | 메모리 256Mi | Redis 8.12.2 한 대, 볼륨 2Gi. consumer가 저장한 번호를 1시간 동안 여기에 기억해 두고, 같은 번호가 다시 오면 저장 전에 가려낸다 |
| traefik | Deployment | 1 | 차트 기본값 | 입구. Gateway API의 규칙을 읽는다 |
| metrics-server | Deployment | 1 | 메모리 128Mi | 노드와 파드의 CPU, 메모리 사용량을 걷는다. ops 노드에 뜬다 |
| argocd | 차트 | 컨트롤러, 저장소 서버, 화면 서버, Redis 하나씩 | 메모리 합 1,472Mi | Git의 배포 구성을 보고 클러스터를 맞춘다. 저장소와 운영 도구와 backend를 맡는다. ops 노드에 뜬다 |
| prometheus | 차트 | Prometheus, Grafana, 오퍼레이터, kube-state-metrics 하나씩. node-exporter는 노드마다 | 메모리 합 1,376Mi | 노드와 파드의 지표를 이틀 치 쌓아 두고 그래프로 본다. node-exporter 말고는 ops 노드에 뜬다 |
| clickhouse-operator | 차트 | 1 | 메모리 128Mi | `ClickHouseInstallation`을 보고 ClickHouse의 StatefulSet, Service, 설정을 만든다(Altinity). ops 노드에 뜬다 |
| redis-operator | 차트 | 1 | 메모리 128Mi | `Redis`를 보고 Redis의 StatefulSet, Service, 볼륨을 만든다(OT-CONTAINER-KIT). ops 노드에 뜬다 |

- backend의 한도는 [`measurements/local-baseline`](../../measurements/local-baseline/README.md)의 Compose 측정 환경과 같다. 저장소의 한도는 제 노드에 들어가게 줄였다. 메모리는 요청과 한도를 같게 둔다.
- 같은 역할의 파드는 앱 노드 두 대에 나뉘어 뜬다(`topologySpreadConstraints`). 권고로만 두면 빈 노드 한 대에 몰린다.
- 입구의 규칙은 팀 AWS 환경의 로드 밸런서 규칙과 같다. 이벤트를 받는 두 주소의 POST만 ingest로 가고, 같은 주소의 조회와 나머지 `/v1`은 api로 간다. `/actuator`는 열지 않는다.
- Kafka는 브로커 세 대가 컨트롤러를 겸한다(KRaft). 토픽은 복제 3이고 복제본 둘에 쓰여야 받은 것으로 친다. 한 대가 죽어도 수집은 계속된다. 잰 값은 [`measurements/broker-failure/README.md`](../../measurements/broker-failure/README.md)에 있다.
  - 브로커 수를 바꾸면 Kafka의 StatefulSet과 볼륨을 지우고 다시 만든다. 정족수의 구성원을 띄운 뒤에 바꿀 수 없다.
- ClickHouse는 한 대다. 복제가 없어 Keeper를 두지 않는다. StatefulSet을 직접 적지 않고 `infra/clickhouse.yaml`의 `ClickHouseInstallation`을 운영 도구가 읽어 만든다.
  - 앱은 Service `clickhouse`의 8123(HTTP)으로 `clickhouse` Secret의 계정을 써서 들어온다. 기본 계정(`default`)은 ClickHouse 파드 안에서만 쓸 수 있다.
  - 조회 스레드를 줄이는 기준(`max_threads_min_free_memory_per_thread`)을 256MiB로 낮춰 두었다. 기본값 1GiB로는 3Gi 파드에서 같은 조회의 스레드가 2개와 1개를 오간다. 잰 값은 [`measurements/sort-key/README.md`](../../measurements/sort-key/README.md)의 "조회 스레드 수"에 있다.
  - 이벤트 표는 `scripts/up.sh`가 [`backend/src/main/resources/clickhouse/event.sql`](../../backend/src/main/resources/clickhouse/event.sql)로 만든다. backend의 시험이 쓰는 것과 같은 파일이다.
  - 전환 단계가 1이면 consumer가 이벤트를 여기에도 쓴다. 부하 중에 켜고 잰 값은 [`measurements/dual-write/README.md`](../../measurements/dual-write/README.md)에 있다.
  - 단계를 2로 올리면 사용량 조회마다 ClickHouse의 집계와 견준다. 켜고 잰 값은 [`measurements/shadow-read/README.md`](../../measurements/shadow-read/README.md)에 있다. 재고 나서 단계는 1로 돌려 두었다.
  - 이중 쓰기를 켜기 전에 쌓인 이벤트도 옮겨 두었다. 지금은 PostgreSQL과 건수가 같다.
- Redis는 한 대이고 app 노드에 뜬다. 요청이 지나가는 길에 있어 backend와 같은 노드에 두었다. `infra/redis.yaml`의 `Redis`를 운영 도구가 읽어 만든다.
  - 이미지는 공식 `redis:8.12.2`다. 운영 도구가 주는 이미지는 8.10.1까지이고 backend의 시험은 8.12.2에서 돌렸다.
  - 운영 도구는 원래 제 이미지에 든 시작 스크립트로 설정을 만든다. 공식 이미지에는 그 스크립트가 없어, 그대로 띄우면 디스크 기록(`appendonly`)이 꺼진다. 그 상태로 번호 1,500개를 쓰고 강제로 죽였더니 마지막 500개가 사라졌다.
  - 그래서 운영 도구의 `GenerateConfigInInitContainer` 기능을 켰다. 준비 컨테이너가 설정 파일을 만들고 Redis가 그 파일로 뜬다. 켠 뒤에는 강제로 죽여도 1,500개가 그대로 남았다. 운영 도구가 실험 단계로 적어 둔 기능이다.
  - 디스크에는 1초마다 내보낸다(Redis의 기본값). 갑자기 죽으면 잃는 것은 마지막 1초다.
  - 비밀번호는 두지 않았다. Service가 ClusterIP라 클러스터 안에서만 닿는다.
  - consumer는 차트의 `duplicateWindow.size`(1시간) 동안 번호를 기억한다. 비우면 창을 두지 않고 Redis에 붙지 않는다. 켜고 잰 값은 [`measurements/duplicate-window/README.md`](../../measurements/duplicate-window/README.md)의 "창을 켰을 때"에 있다.
- 예약 작업은 api 파드 둘에서 모두 돈다. 같은 회차를 한 번만 실행하는 것은 backend가 `scheduled_job_run` 표의 유일 조건으로 막는다.
- backend는 `local` 프로파일로 뜬다. 데모 도입사와 공개된 로컬 키가 들어간다. 비밀값도 노트북 전용 값이다.

## 노드

worker 여덟 대를 역할마다 다른 크기의 서버처럼 자른다. 크기는 팀의 AWS 운영 인스턴스를 따랐다.

| 역할 | 대수 | 크기 | 파드 몫 | 본뜬 인스턴스 | 뜨는 것 |
| --- | --- | --- | --- | --- | --- |
| app | 2 | 2 vCPU, 4GB | 메모리 3.5Gi | t4g.medium | ingest, api, consumer, traefik, redis |
| db | 1 | 2 vCPU, 4GB | 메모리 3.5Gi | db.t4g.medium | postgres |
| kafka | 3 | 2 vCPU, 2GB | 메모리 1.5Gi | kafka.t3.small | kafka 브로커 하나씩 |
| clickhouse | 1 | 2 vCPU, 4GB | 메모리 3.5Gi | 팀 환경에 없다 | clickhouse |
| ops | 1 | 2 vCPU, 4GB | 메모리 3.5Gi | t4g.medium(팀의 모니터링 서버) | metrics-server, Argo CD, Prometheus, Grafana, clickhouse-operator, redis-operator |

- kind의 노드는 그대로 두면 노트북 전체를 자기 용량으로 안다. kubelet의 예약(`system-reserved`)으로 파드 몫을 줄이고, 노드 컨테이너에 CPU와 메모리 한도를 건다.
- 노드마다 `meterengine/node` 라벨에 역할이 있다. app이 아닌 노드는 같은 키의 taint로 막아 제 역할의 파드만 받는다.
- 팀의 PostgreSQL과 Kafka는 클러스터 밖의 관리형 서비스다. 여기서는 전용 노드에 둔 파드다.
- 노드 한도의 합은 메모리 25GB, CPU 16개로 노트북(Docker 24GB, 10코어)보다 크다. 한도는 상한이고 평상시 사용은 6GB쯤이다.
- control-plane은 자르지 않는다. 앱 파드는 거기에 뜨지 않는다.

## 파일

| 경로 | 내용 |
| --- | --- |
| `kind/cluster.yaml` | control-plane의 정의. 입구의 NodePort 30080을 노트북의 28080으로 연다 |
| `scripts/create-cluster.sh` | 클러스터를 만들고 worker를 역할마다 정한 수와 크기로 자른다. 수와 크기는 이 파일의 상수다 |
| `infra/` | 네임스페이스, PostgreSQL, Kafka, ClickHouse와 날마다 도는 백업, Redis, ECR의 로그인 토큰을 새로 받는 작업 |
| `gateway/traefik-values.yaml` | Traefik 차트에 주는 값 |
| `ops/metrics-server-values.yaml` | metrics-server 차트에 주는 값 |
| `ops/argocd-values.yaml` | Argo CD 차트에 주는 값 |
| `ops/storage-application.yaml` | Argo CD에게 저장소(`infra/`)를 맡기는 정의 |
| `ops/tools-application.yaml` | Argo CD에게 운영 도구를 맡기는 정의. 차트의 판이 여기에 있다 |
| `ops/argocd-application.yaml` | Argo CD에게 backend를 맡기는 정의. 차트는 이 저장소에서, 값은 배포 구성 저장소에서 읽게 한다 |
| `ops/prometheus-values.yaml` | kube-prometheus-stack 차트에 주는 값 |
| `ops/clickhouse-operator-values.yaml` | Altinity clickhouse-operator 차트에 주는 값 |
| `ops/redis-operator-values.yaml` | OT-CONTAINER-KIT redis-operator 차트에 주는 값 |
| `chart/` | backend의 헬름 차트. 역할별 Deployment와 Service, HTTPRoute, 이벤트를 옮기는 Job(꺼 둔다) |
| `scripts/env.sh` | 이 클러스터 전용 접속 파일(`.kubeconfig`)을 가리킨다 |
| `scripts/up.sh` | 클러스터부터 앱까지 차례로 띄운다 |
| `scripts/argocd-sync.sh` | Argo CD의 자동 맞춤을 잠깐 멈추고 다시 켜는 함수. 측정 스크립트가 불러 쓴다 |
| `scripts/apply-application.sh` | Argo CD에 backend를 맡기고, 이미지를 받을 ECR의 주소를 채운다 |
| `scripts/load-aws-secrets.sh` | 파라미터 스토어의 키를 클러스터의 Secret에 넣는다 |
| `scripts/restore-event-check.sh` | S3의 백업을 별도 데이터베이스에 되살려 지금 표와 비교한다 |
| `scripts/down.sh` | 클러스터를 지운다 |

## 사전 준비

- Docker(메모리 24GB), kind, kubectl, helm.
- Docker의 CPU나 메모리를 바꾸면 클러스터를 지우고 다시 만든다. 파드 몫은 만들 때의 Docker 크기로 계산한다.
- 처음 띄울 때 Gateway API의 CRD와 Traefik, metrics-server, Argo CD, kube-prometheus-stack, clickhouse-operator, redis-operator 차트를 인터넷에서 받는다. 판은 `scripts/up.sh`(Gateway API, Argo CD)와 `ops/tools-application.yaml`(나머지)에 고정돼 있다. backend의 판은 배포 구성 저장소의 값 파일에서 읽는다.

## 띄우기

```
deploy/kubernetes/scripts/up.sh
```

- 끝나면 `http://localhost:28080`으로 요청을 받는다.
- 이미 띄운 것은 그대로 두고 빠진 것만 채운다. 다시 실행해도 된다.

## 클러스터 보기

셸에 다른 클러스터의 `KUBECONFIG`가 잡혀 있을 수 있다. kubectl과 helm을 쓰기 전에 이 클러스터의 접속 파일을 먼저 잡는다.

```
source deploy/kubernetes/scripts/env.sh
kubectl -n meterengine get pods -o wide
kubectl top nodes
```

- `kubectl top`은 metrics-server가 15초마다 걷은 값을 보여 준다. 부하 중의 기록은 [`measurements/node-usage`](../../measurements/node-usage/README.md)의 스크립트로 남긴다.

## ClickHouse에 질의하기

```
source deploy/kubernetes/scripts/env.sh
kubectl -n meterengine exec -it chi-meterengine-events-0-0-0 -c clickhouse -- clickhouse-client
```

- 파드 안에서는 기본 계정으로 비밀번호 없이 들어간다.

## 지표를 그래프로 보기

```
kubectl -n monitoring port-forward svc/prometheus-grafana 13000:80
kubectl -n monitoring get secret prometheus-grafana -o jsonpath='{.data.admin-password}' | base64 -d
```

- `http://localhost:13000`에 `admin`과 위 명령이 내는 비밀번호로 들어간다. 차트가 넣어 주는 대시보드(노드, 파드, 네임스페이스별 사용량)가 있다.
- Prometheus는 15초마다 걷고 이틀 치를 둔다. 걷는 것은 노드(node-exporter), 파드(kubelet), 쿠버네티스 객체의 상태(kube-state-metrics)다.
- 끈 것: Alertmanager(알림을 받을 곳이 없다), API 서버와 컨트롤 플레인 구성 요소의 지표.
- ops 노드는 메모리 요청 합이 파드 몫의 95%다(3,410Mi). Argo CD에 저장소와 운영 도구까지 맡기며 75%(2,706Mi)에서 늘었다. 도구를 더 올릴 자리는 없다. 처음에는 3GB로 잘라 95%였고 Grafana가 384Mi 한도에서 메모리 부족으로 다섯 번 죽어, 본뜬 인스턴스의 크기인 4GB로 키우고 Grafana의 한도를 512Mi로 올렸다. 아래 그림은 키우기 전의 값이다.

![ops 노드의 도구별 메모리와 한도](../../docs/transition/2026-12-23/figures/day4-ops-memory.png)

## Argo CD 화면 보기

입구를 열지 않았다. 포트 포워드로 본다.

```
kubectl -n argocd port-forward svc/argocd-server 18081:80
kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d
```

- `http://localhost:18081`에 `admin`과 위 명령이 내는 비밀번호로 들어간다. 비밀번호는 설치할 때 클러스터 안에서 만들어진 값이다.
- 맡긴 것은 셋이다. 셋으로 나눈 것은 맞추는 방식이 달라야 하기 때문이다.

| Application | 맡은 것 | Git이 바뀌면 | Git에서 빠지면 |
| --- | --- | --- | --- |
| `meterengine` | api, ingest, consumer | 바로 맞춘다 | 지운다 |
| `meterengine-storage` | PostgreSQL, Kafka, ClickHouse, Redis, 백업과 이미지 토큰의 예약 작업 | 차이만 보여 준다. 사람이 Sync를 누른다 | 두고 알린다 |
| `cluster-tools` | Traefik, metrics-server, Prometheus와 Grafana, 두 운영 도구(ClickHouse, Redis) | 바로 맞춘다 | 두고 알린다 |

- Argo CD 자신과 네임스페이스, Gateway API의 CRD는 맡기지 않는다. `scripts/up.sh`가 올린다.
- 운영 도구를 `helm upgrade`로 직접 바꾸지 않는다. Argo CD가 Git의 내용으로 되돌린다. `helm list`에 남은 기록은 맡기기 전의 것이다.
- Redis는 맡길 때 한 번 다시 떴다. Argo CD가 붙인 표시를 Redis의 운영 도구가 파드까지 옮긴다. 나머지 저장소와 도구는 그대로였다.
- 저장소를 Sync할 때 Prune을 켜지 않는다. 켜면 Git에서 빠진 저장소를 지운다.
- 지금 상태는 화면 없이도 본다: `kubectl -n argocd get applications`. `Synced`는 클러스터가 Git과 같다는 뜻이고 `Healthy`는 파드가 모두 준비됐다는 뜻이다.

## 새 판 올리기

backend는 Argo CD가 올린다. 양식(차트)은 이 저장소의 `transition` 브랜치에서, 값(판과 대수)은 배포 구성 저장소 [moonino/meterengine-deploy](https://github.com/moonino/meterengine-deploy)의 `meterengine/values.yaml`에서 읽는다.

`transition`에 `backend/`가 바뀐 PR을 머지하면 GitHub Actions([`backend-deploy.yml`](../../.github/workflows/backend-deploy.yml))가 시험하고, 이미지를 ECR에 올리고, 배포 구성 저장소의 `image.tag`를 그 커밋으로 바꾼다. 손으로 할 일은 없다.

- Argo CD는 2~3분마다 Git을 본다. 기다리지 않으려면 `kubectl -n argocd annotate application meterengine argocd.argoproj.io/refresh=normal --overwrite`로 바로 보게 한다.
- 파드는 하나씩 바뀐다. 새 파드가 준비된 뒤에 옛 파드가 내려간다(`maxSurge: 1`, `maxUnavailable: 0`).
- 되돌릴 때는 배포 구성 저장소의 커밋을 되돌려(`git revert`) push한다.
- 클러스터를 직접 바꾸면 Argo CD가 Git의 내용으로 되돌린다(`selfHeal`). `kubectl scale`로 api를 3대로 늘렸더니 몇 초 뒤 2대로 돌아왔다. 대수를 바꾸려면 배포 구성 저장소의 값을 바꾼다.
- 넘겨받을 때 파드는 다시 뜨지 않았다. 배포 구성 저장소의 값으로 만든 결과가 그때 클러스터에 떠 있던 것과 같았다.
- `measurements/`의 스크립트 가운데 `helm upgrade`로 값을 잠깐 바꾸는 넷(`backfill-under-load.sh`, `reads-during-backfill.sh`, `switch-under-load.sh`, `rollout-under-load.sh`)은 재는 동안 Argo CD의 자동 맞춤을 멈추고 끝나면 다시 켠다(`scripts/argocd-sync.sh`). 판은 지금 떠 있는 것을 그대로 쓴다.
- Argo CD가 되돌리는 것은 Git의 정의에 있는 값이다. 정의에 없는 값을 누가 더하면(예: 파드 템플릿에 주석을 하나 붙인다) 알아채지 못하고 그대로 둔다. `rollout-under-load.sh`가 붙인 주석이 다시 켠 뒤에도 남는 것을 보고, 스크립트가 끝날 때 걷어 내게 했다.

## 이미 쌓인 이벤트를 ClickHouse로 옮기기

이중 쓰기를 켜기 전에 PostgreSQL에 쌓인 이벤트를 옮기는 Job이다. 같은 backend 이미지를 역할 `backfill`로 띄운다.

1. 전환 단계를 1(이중 쓰기)로 바꾸고 30초 넘게 기다린다.
2. Job을 켠다.

```
source deploy/kubernetes/scripts/env.sh
helm upgrade meterengine deploy/kubernetes/chart -n meterengine --reset-values --set backfill.enabled=true
kubectl -n meterengine logs -f job/event-backfill
```

3. 어디까지 옮겼는지 본다. `read_count`에서 `inserted_count`를 뺀 것이 이미 있어서 넣지 않은 건수다.

```
kubectl -n meterengine exec postgres-0 -- psql -U meterengine -d meterengine -c "SELECT * FROM event_backfill"
```

- 단계가 0이거나 바꾼 지 30초가 안 됐으면 Job이 옮기지 않고 실패로 끝난다. 그 사이에 받은 이벤트가 빠지지 않게 하려는 것이다.
- 처음 시작한 시각을 `received_end_at`에 적고 그보다 앞에 받은 이벤트만 옮긴다. 그 뒤에 받은 것은 이중 쓰기가 넣는다.
- 기본 키 차례로 `backfill.batchSize`건씩 읽어 넣고 `backfill.pause`만큼 쉰다. 두 값이 옮기는 속도를 정한다.
- 파드가 죽으면 Job이 새 파드로 다시 돌리고(`backfill.backoffLimit`번까지) 적어 둔 자리 다음부터 이어 간다. 마지막 묶음은 다시 읽을 수 있는데 이미 있는 이벤트는 넣지 않는다.
- 기본 속도로 옮기고, 옮기는 동안 사용량 조회의 중앙값이 10% 넘게 느려지면 쉬는 시간을 늘린다. 까닭은 [`measurements/backfill/README.md`](../../measurements/backfill/README.md)의 "옮기는 속도를 정하는 기준"에 있다.
- 속도를 바꾸려면 `--set backfill.enabled=true`를 뺀 명령으로 Job을 지우고 값을 바꿔 다시 켠다. Job의 파드 틀은 만든 뒤에 고칠 수 없다.
- 다 옮기면 `finished_at`이 차고 파드가 Completed로 끝난다. 그 뒤에 다시 켜도 아무것도 넣지 않는다.
- 두 저장소가 같은지는 [`measurements/dual-write/README.md`](../../measurements/dual-write/README.md)의 대조 스크립트로 본다.
- 이 클러스터에서는 2026-12-23에 옮겼다. 그 뒤로 전환 단계는 1이다. 잰 값은 [`measurements/backfill/README.md`](../../measurements/backfill/README.md)에 있다.
- 2026-12-24에 표의 정의가 바뀌어(넣을 때 꺼내 두는 열 셋) 아래 절차로 다시 옮겼다.
- 같은 날 정렬 키가 바뀌어(사용량 조회 순과 번호의 블룸 필터) 한 번 더 옮겼다. 1,406,176건에 115초였다. 옛 표는 `event_before_sort_key`로 남아 있다. 잰 값은 [`measurements/sort-key/README.md`](../../measurements/sort-key/README.md)에 있다.

### 표의 정의가 바뀌었을 때

`event.sql`은 표가 없을 때만 만든다. 열이 바뀌면 표를 새로 만들고 다시 옮긴다. 원본은 PostgreSQL에 있다. 부하가 없을 때 한다. 하는 동안 받는 이벤트는 이중 쓰기가 새 표에 넣는다.

```
source deploy/kubernetes/scripts/env.sh
clickhouse_client() { kubectl -n meterengine exec -i chi-meterengine-events-0-0-0 -c clickhouse -- clickhouse-client "$@"; }
clickhouse_client -q "RENAME TABLE event TO event_before_change"
clickhouse_client --multiquery < backend/src/main/resources/clickhouse/event.sql
clickhouse_client -q "SHOW CREATE TABLE event"
helm upgrade meterengine deploy/kubernetes/chart -n meterengine --reset-values
kubectl -n meterengine exec postgres-0 -- psql -U meterengine -d meterengine -c "DELETE FROM event_backfill"
helm upgrade meterengine deploy/kubernetes/chart -n meterengine --reset-values --set backfill.enabled=true
kubectl -n meterengine wait --for=condition=complete job/event-backfill --timeout=600s
helm upgrade meterengine deploy/kubernetes/chart -n meterengine --reset-values
measurements/dual-write/scripts/compare-stores.sh 2026-01-01T00:00:00+09:00 2027-01-01T00:00:00+09:00
```

- 옛 표는 지우지 않고 이름을 바꿔 둔다. 새 표가 PostgreSQL과 같은 것을 확인한 뒤 `DROP TABLE event_before_change`로 지운다.
- 한 줄씩 실행하고, 새 표가 만들어진 것을 `SHOW CREATE TABLE`로 본 뒤에 다음으로 간다. 명령을 변수에 담으면 zsh에서는 낱말로 나뉘지 않아 실행되지 않는다. 2026-12-24에 그렇게 새 표를 만들지 못한 채 다음 줄로 넘어가 10분 동안 `event` 표가 없었다. 부하가 없던 때라 잃은 이벤트는 없었다.
- 이름을 바꾼 뒤 새 표를 만들기까지는 `event` 표가 없다. 그 사이에 받은 이벤트는 ClickHouse에 넣지 못하므로 부하가 없을 때 한다.
- 새 정의로 넣는 판의 이미지가 먼저 떠 있어야 한다(`chart/values.yaml`의 `image.tag`). 옛 판은 새 열을 채우지 않는다.
- `event_backfill`의 줄을 지워야 Job이 처음부터 다시 옮긴다. 지우지 않으면 다 옮긴 것으로 보고 아무것도 넣지 않는다.
- 부하가 없으면 `--set backfill.pause=0ms`를 더해 쉬지 않고 옮겨도 된다. 1,309,012건에 98초였다.

## ClickHouse 백업과 복구

날마다 새벽 4시(한국 시각)에 이벤트 표 전체를 S3에 백업한다(`infra/clickhouse-backup.yaml`). 하나하나가 전체 백업이라 백업 하나만 있으면 복구할 수 있다. 7일이 지난 백업은 S3가 지운다. 노트북이 잠들면 잔 시간만큼 늦게 돈다.

버킷과 키는 [`deploy/aws`](../aws/README.md)에서 먼저 만든다. 클러스터를 다시 만들면 `scripts/load-aws-secrets.sh`가 같은 키를 다시 넣는다. 새로 만든 키는 몇 초 지나야 쓸 수 있다.

바로 백업하고, 되살려 비교한다.

```
kubectl -n meterengine create job --from=cronjob/clickhouse-backup backup-now
kubectl -n meterengine logs job/backup-now
deploy/kubernetes/scripts/restore-event-check.sh <로그에 나온 백업 이름>
```

- 비교가 끝나도 되살린 데이터베이스 `restore_check`는 남는다. 다 봤으면 `DROP DATABASE restore_check`로 지운다.
- 2027-01-01에 1,584,228건을 백업하고 되살려 건수와 내용이 같은 것을 확인했다. 백업 하나는 약 59MiB이고, 백업은 몇 초, 되살려 비교하는 데는 23초 걸렸다.

### 표를 잃었을 때

백업에는 백업한 때까지의 이벤트만 있다. 그 뒤의 이벤트는 Kafka(7일 보관)를 다시 읽어 채운다. 표가 없는 동안에도 수집은 계속 받고, 컨슈머는 저장에 실패한 자리에서 기다린다.

1. Argo CD의 자동 맞춤을 멈춘다(`scripts/argocd-sync.sh`). 멈추지 않으면 다음 단계에서 끈 컨슈머를 Argo CD가 다시 켠다.
2. 컨슈머를 0개로 줄이고 파드가 사라질 때까지 기다린다. 켜 두면 복사가 끝나기 전에 새 이벤트를 넣는다.
3. 가장 최근 백업을 `RESTORE TABLE default.event FROM S3(...)`로 되살린다.
4. 컨슈머 그룹 `event-ingest`가 읽을 위치를 백업을 시작한 때보다 조금 앞으로 되돌린다(`kafka-consumer-groups.sh --reset-offsets --to-datetime`). 이미 읽었다고 표시한 이벤트는 되돌리지 않으면 건너뛴다. 겹쳐 읽은 이벤트는 컨슈머가 거른다.
5. Redis를 비운다. 비우지 않으면 최근 1시간의 이벤트를 이미 저장한 것으로 알고 버린다.
6. 백업한 뒤에 보관한 고객을 복원한다. 복원하지 않으면 보관하기 전에 받은 이벤트까지 거절한다.
7. 컨슈머를 다시 켠다. 밀린 것이 0이 되면 6에서 복원한 고객을 다시 보관하고 자동 맞춤을 켠다.

이 순서는 시험용 환경에서 확인했다([`measurements/recovery-drill`](../../measurements/recovery-drill/README.md)). 1은 시험용 환경에 Argo CD가 없어 확인하지 않았고, 도는 표로는 해 보지 않았다.

## 지우기

```
deploy/kubernetes/scripts/down.sh
```

- 클러스터와 그 안의 데이터가 모두 사라진다.

## 아직 없는 것

- backend가 ClickHouse에서 읽는 것, ClickHouse의 지표를 Prometheus로 걷는 것.
- Redis의 이중화.
- 파드 자동 확장, TLS, backend가 내는 지표를 Prometheus로 걷는 것, 알림.
- 테스트 키의 분당 한도는 파드마다 따로 센다. 파드가 둘이면 한도가 사실상 두 배가 된다.
