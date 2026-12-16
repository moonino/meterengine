# rolling-update

새 판을 올리는 동안 요청이 끊기는지 재는 측정이다. [상시 부하](../steady-load/README.md)를 건 채 backend를 새로 띄우고 실패한 요청을 센다.

- 같은 노트북에서 잰 값끼리만 견준다.
- 명령은 레포 루트에서 실행한다.

| 경로 | 내용 |
| --- | --- |
| `scripts/recreate-under-load.sh` | Compose에서 부하를 건 채 backend 컨테이너를 새로 띄운다 |

## Compose에서 재기

1일 차 기준선 데이터를 건드리지 않게 프로젝트 이름을 따로 주어 띄운다.

```
docker compose -p meterengine-restart -f measurements/local-baseline/compose.yml up -d --build
measurements/rolling-update/scripts/recreate-under-load.sh <실행 이름>
docker compose -p meterengine-restart -f measurements/local-baseline/compose.yml down -v
```

- `meterengine-baseline` 프로젝트와 포트가 같아 둘을 함께 띄울 수 없다.

## 결과 (2026-12-16)

수집 초당 100건, 조회 초당 5건을 90초 동안 보내는 중에 쟀다. 세 번 쟀고 보내지 못한 요청은 모두 0이었다.

| 경우 | 수집 실패 | 조회 실패 | 첫 실패부터 마지막 실패까지 |
| --- | --- | --- | --- |
| Compose, 컨테이너 새로 띄우기 | 1,040 / 1,043 / 1,115 | 52 / 52 / 56 | 10.4~11.1초 |

- backend가 하나라 새로 띄우는 동안 요청을 받을 곳이 없다. 그동안의 요청이 모두 실패한다.

재지 않은 것: 이미지가 바뀌는 실제 배포, DB 스키마가 바뀌는 배포, 초당 100건보다 큰 부하.
