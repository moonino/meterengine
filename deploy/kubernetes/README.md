# kubernetes

노트북 한 대의 kind 클러스터에 지금 시스템을 올리는 구성이다. 팀의 AWS 배포([`deploy/README.md`](../README.md))와 따로 돌고, 그쪽 자원을 건드리지 않는다.

- 명령은 레포 루트에서 실행한다.

## 구성

| 대상 | 종류 | 수 | 한도 | 맡는 일 |
| --- | --- | --- | --- | --- |
| postgres | StatefulSet | 1 | CPU 2, 메모리 4Gi | 볼륨 20Gi |
| kafka | StatefulSet | 1 | CPU 2, 메모리 2Gi | 브로커 1대, 복제 1, 볼륨 20Gi |

- 노드는 control-plane 하나와 worker 셋이다. worker는 한 대가 2 vCPU, 메모리 6GB인 서버처럼 자른다. 파드가 쓸 수 있는 몫은 CPU 2, 메모리 5.5Gi다.
  - kind의 노드는 그대로 두면 노트북 전체를 자기 용량으로 안다. kubelet의 예약(`system-reserved`)으로 파드 몫을 줄이고, 노드 컨테이너에 CPU와 메모리 한도를 건다.
  - control-plane은 자르지 않는다. 앱 파드는 거기에 뜨지 않는다.
- 한도는 [`measurements/local-baseline`](../../measurements/local-baseline/README.md)의 Compose 측정 환경과 같다. 메모리는 요청과 한도를 같게 둔다.
- 비밀값은 노트북 전용 값이다.

| 경로 | 내용 |
| --- | --- |
| `kind/cluster.yaml` | 클러스터 정의. 입구의 NodePort 30080을 노트북의 28080으로 연다 |
| `scripts/create-cluster.sh` | 클러스터를 만들고 worker를 정한 크기로 자른다. 크기는 이 파일의 상수다 |
| `infra/` | 네임스페이스, PostgreSQL, Kafka |
| `scripts/env.sh` | 이 클러스터 전용 접속 파일(`.kubeconfig`)을 가리킨다 |
| `scripts/up.sh` | 클러스터와 저장소를 차례로 띄운다 |
| `scripts/down.sh` | 클러스터를 지운다 |

## 사전 준비

- Docker(메모리 22GB 이상), kind, kubectl. Docker 메모리가 모자라면 `create-cluster.sh`가 멈춘다.
- Docker의 CPU나 메모리를 바꾸면 클러스터를 지우고 다시 만든다. 파드 몫은 만들 때의 Docker 크기로 계산한다.

## 띄우기

```
deploy/kubernetes/scripts/up.sh
```

- 이미 띄운 것은 그대로 두고 빠진 것만 채운다. 다시 실행해도 된다.

## 클러스터 보기

셸에 다른 클러스터의 `KUBECONFIG`가 잡혀 있을 수 있다. kubectl을 쓰기 전에 이 클러스터의 접속 파일을 먼저 잡는다.

```
source deploy/kubernetes/scripts/env.sh
kubectl -n meterengine get pods -o wide
```

## 지우기

```
deploy/kubernetes/scripts/down.sh
```

- 클러스터와 그 안의 데이터가 모두 사라진다.

## 아직 없는 것

- backend와 입구.
- Git의 변경을 보고 스스로 배포하는 것(Argo CD), 파드 자동 확장, TLS, 지표 수집.
