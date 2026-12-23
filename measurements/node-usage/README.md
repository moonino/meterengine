# node-usage

부하를 거는 동안 노드마다 CPU와 메모리를 얼마나 쓰는지 적는 측정이다. 어느 노드가 먼저 한도에 닿는지 본다.

- 클러스터([`deploy/kubernetes`](../../deploy/kubernetes/README.md))에서만 잰다. metrics-server가 떠 있어야 한다.
- 같은 노트북에서 잰 값끼리만 견준다.
- 명령은 레포 루트에서 실행한다.

| 경로 | 내용 |
| --- | --- |
| `scripts/record-node-usage.sh` | 정한 시간 동안 노드별 CPU와 메모리를 15초마다 CSV로 적는다 |

## 적기

부하를 거는 명령 옆에서 함께 돌린다.

```
measurements/node-usage/scripts/record-node-usage.sh <적을 CSV 파일> <적을 시간(초)> &
BASE_URL=http://localhost:28080 measurements/steady-load/scripts/steady-load.sh <실행 이름> <보낼 시간(초)>
wait
```

- CSV의 열은 `elapsed_seconds,node,role,cpu_millicores,memory_mi`다. CPU 1,000이 코어 하나다.
- 값은 metrics-server가 15초마다 걷은 것이다. 한 칸이 그 구간의 평균이라, 그보다 짧게 치솟은 것은 낮게 보인다.

## 결과 (2026-12-23)

조건마다 120초(평상시는 60초) 동안 적은 값 가운데 노드별 최대 CPU(밀리코어)다. worker의 한도는 2,000이다.

![조건별 노드 최대 CPU](../../docs/transition/2026-12-21/figures/day3-node-cpu.png)

| 노드 | 평상시 | 수집 초당 100건 | 수집 초당 1,000건 | 초당 100건을 건 채 앱 교체 |
| --- | --- | --- | --- | --- |
| app 1 | 32 | 117 | 441 | 1,551 |
| app 2 | 31 | 100 | 624 | 1,540 |
| db | 25 | 204 | 393 | 323 |
| kafka 1 | 129 | 183 | 414 | 260 |
| kafka 2 | 128 | 147 | 253 | 210 |
| kafka 3 | 131 | 148 | 254 | 204 |
| clickhouse | 17 | 16 | 15 | 25 |
| ops | 21 | 22 | 24 | 32 |
| control-plane | 133 | 123 | 119 | 163 |

- 모든 조건에서 실패한 요청과 보내지 못한 요청은 0건이었다.
- 초당 1,000건까지는 어느 노드도 한도의 3분의 1을 넘지 않았다.
- CPU를 가장 많이 쓴 것은 부하가 아니라 앱 교체다. 새 파드가 뜨는 동안 app 노드 두 대가 한도의 77%까지 썼다. JVM이 뜨면서 쓰는 CPU로 본다(파드별로 재어 확인하지는 않았다).
- 저전력 모드는 꺼져 있었다.

재지 않은 것: 초당 1,000건보다 큰 부하, 조회가 많은 부하, 파드별 사용량.
