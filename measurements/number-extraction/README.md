# number-extraction

ClickHouse의 이벤트 표에서 속성의 숫자를 꺼내는 방법마다, 답이 PostgreSQL과 같은지와 시간이 얼마나 드는지 잰 것이다. 집계를 ClickHouse로 옮기기 전에 방법을 고르려고 쟀다.

- 금액의 근거인 사용량은 속성의 숫자(예: `input_tokens`)를 자릿수 그대로 더한 값이다. PostgreSQL은 `numeric`으로 계산한다. ClickHouse의 `event` 표는 속성을 받은 JSON 글자 그대로 둔다.
- 클러스터([`deploy/kubernetes`](../../deploy/kubernetes/README.md))에서만 잰다. 같은 노트북에서 잰 값끼리만 견준다.
- 명령은 레포 루트에서 실행한다.

| 경로 | 내용 |
| --- | --- |
| `scripts/extraction-cost.sh` | 꺼내는 방법 네 가지로 한 달 사용량을 내어 PostgreSQL의 답과 견주고 시간을 잰다 |
| `scripts/hard-values.sh` | 까다로운 속성마다 PostgreSQL과 ClickHouse의 두 함수가 읽는 숫자를 나란히 낸다 |
| `scripts/usage-store-cost.sh` | 넣을 때 꺼내 둔 열이 생긴 뒤, 두 저장소의 운영 조회와 같은 꼴로 한 달 사용량의 답과 시간을 견준다 |
| `scripts/aggregation-cost.sh` | 합이 아닌 집계(count_distinct, first, last, median, percentile) 하나를 골라 같은 방법으로 견준다 |
| `hard-values.txt` | 까다로운 속성 14가지 |

## 재기

```
measurements/number-extraction/scripts/extraction-cost.sh
measurements/number-extraction/scripts/hard-values.sh
measurements/number-extraction/scripts/usage-store-cost.sh
measurements/number-extraction/scripts/aggregation-cost.sh median
```

- `extraction-cost.sh`는 ClickHouse에 데이터베이스 `number_extraction_probe`를 만들어 `event`를 복사하고, 끝나면(도중에 멈춰도) 지운다. `event` 표와 PostgreSQL은 읽기만 한다.
- 조회는 한 고객사의 한 달 `llm_request` 이벤트에서 고객과 `model` 조합마다, 그리고 고객마다 `input_tokens`의 합을 내는 것이다. PostgreSQL에는 운영 코드(`BillableMetricUsageRepository`)가 합을 낼 때 보내는 SQL과 같은 꼴을 보낸다.
- ClickHouse의 조회는 방법마다 일곱 번, PostgreSQL은 세 번 보낸다. 중복은 `FINAL`로 거른다.
- 재는 조회에는 `max_threads_min_free_memory_per_thread = 0`을 붙인다. ClickHouse가 남은 메모리에 따라 조회 스레드를 2개에서 1개로 줄여 같은 조회가 두 값을 오가기 때문이다. 찾은 과정은 [`sort-key`](../sort-key/README.md)의 "조회 스레드 수"에 있다.
- `hard-values.sh`는 표를 만들지 않는다. 속성 글자를 조회에 직접 넣는다.

견준 방법

| 이름 | 꺼내는 곳 | 방법 |
| --- | --- | --- |
| JSON 함수 | 읽을 때 | `JSONExtractRaw`로 꺼내 십진수로 바꾼다 |
| 글자 그대로 | 읽을 때 | `simpleJSONExtractRaw`로 글자를 그대로 잘라 십진수로 바꾼다 |
| 꺼내 둔 글자 | 넣을 때 | 최상위 속성의 값을 글자로 담은 열(`Map(String, String)`)을 읽어 십진수로 바꾼다 |
| 꺼내 둔 십진수 | 넣을 때 | 숫자 속성을 십진수로 담은 열(`Map(String, Decimal(76, 30))`)을 읽는다 |

- 넣을 때 꺼내 두는 두 방법은 복사 표에 열을 더해 흉내 냈다. 열은 ClickHouse의 JSON 함수로 채웠다. 클러스터의 값이 작은 정수뿐이라 값은 같다. 실제로는 넣는 쪽(Java)이 꺼낸다.

## 결과 (2026-12-24)

이벤트는 1,309,012건이다. 세 번 쟀다.

![꺼내는 방법마다의 조회 시간](../../docs/transition/2026-12-25/figures/day6-number-extraction.png)

| 방법 | 답 | 조회 시간의 중앙값(ms, 세 번) | 메모리 |
| --- | --- | --- | --- |
| PostgreSQL(지금의 SQL) | 기준(500줄, 합 3,814,741,000) | 1,320~1,410(아홉 번, 가운데 1,331) | 재지 않음 |
| JSON 함수 | 같다 | 283, 291, 278 | 45~48MiB |
| 글자 그대로 | 같다 | 159, 152, 160 | 45~48MiB |
| 꺼내 둔 글자 | 같다 | 199, 194, 198 | 47MiB |
| 꺼내 둔 십진수 | 같다 | 165, 169, 165 | 46MiB |

- 네 방법 모두 PostgreSQL과 답이 같다. 클러스터의 값이 작은 정수뿐이어서다. 방법을 가르는 것은 아래의 까다로운 값이다.
- 방법 사이의 차이는 0.13초 안이다. PostgreSQL과의 차이(1.0초 이상)에 견주면 작다.
- 위의 값은 조회 스레드가 2개일 때다. 스레드를 고정한 뒤 다시 세 번 재도 같았다(JSON 함수 295, 289, 288ms). 스레드가 1개로 줄어든 상태에서는 JSON 함수 500ms, 글자 그대로 284ms, 꺼내 둔 글자 349ms, 꺼내 둔 십진수 312ms였다(한 번).
- 열의 크기(압축): `properties` 25.1MiB, 꺼내 둔 글자 15.6MiB, 꺼내 둔 십진수 35.9MiB. 표 전체는 47.6MiB다.
- PostgreSQL의 SQL에서 속성 값 조합을 만드는 부분을 `jsonb_build_object`로 줄이면 0.68초가 된다. 운영 코드의 꼴로 재야 한다.

까다로운 값에서 읽는 숫자

| 속성 | PostgreSQL | JSON 함수 | 글자 그대로 |
| --- | --- | --- | --- |
| `{"value": 1.50}` | 1.50 | 1.5(끝의 0이 없다) | 1.5(꺼낸 글자에는 1.50으로 남아 있다) |
| `{"value": 0.1234567890123456789}` | 그대로 | **0.12345678901234568** | 그대로 |
| 정수부 30자리, 소수부 18자리 | 그대로 | **123456789012345680000000000000** | 그대로 |
| `{"value": 1E-30}` | 소수 30자리 | 같다 | 같다 |
| 소수부 37자리 | 그대로 | **17자리에서 끊긴다** | **30자리에서 끊긴다** |
| 정수부 47자리 | 그대로 | **숫자로 보지 않는다** | **읽지 못한다** |
| `{"value": 1e3}` | 1000 | 같다 | 같다 |
| `{"value": -0.0}` | 0.0 | 0 | 0 |
| `{"value": "7"}`, `{"value": true}` | 숫자 아님 | 같다 | 같다 |
| `{"nested": {"value": 9}, "value": 1}` | 1 | 1 | **9** |
| `{"note": "\"value\": 3", "value": 4}` | 4 | 4 | 4 |
| `{"value" : 5}` | 5 | 5 | **읽지 못한다** |
| `{"value":1,"value":2}` | 2 | **1** | **1** |

- **ClickHouse의 JSON 함수는 숫자를 실수(Double)로 한 번 바꾼다.** `JSONExtractRaw`, `JSONExtract(..., 'Decimal256(30)')`, `JSONExtractKeysAndValuesRaw`, `JSON_VALUE`, `JSON` 형식 모두 같았다. 유효숫자 17자리쯤부터 달라지고 끝의 0이 사라진다.
- `simpleJSONExtractRaw`는 글자를 그대로 잘라 준다. 대신 JSON을 읽지 않고 `"이름":`을 찾는다. 안쪽 객체에 같은 이름의 키가 먼저 나오면 그 값을 집는다.
- 마지막 두 줄(콜론 앞의 공백, 같은 키가 두 번)은 `event` 표에 생기지 않는다. 이중 쓰기는 Java가 다시 쓴 글자를, 옮기기는 PostgreSQL이 정리한 글자를 넣는다.
- 소수부 31자리 이상이나 정수부 47자리 이상은 어느 방법이든 ClickHouse의 십진수(모두 합쳐 76자리)에 담기지 않는다. 수집 API는 지금 PostgreSQL `numeric`의 한도(정수부 131,072자리, 소수부 16,383자리)까지 받는다.

## 확인하지 않은 것

- 넣을 때 꺼내 두는 방법은 흉내만 냈다. Java가 꺼내 넣는 시간과 그렇게 넣은 값의 자릿수는 재지 않았다.
- 한 가지 조회(합, 속성 값 조합 하나)만 쟀다. 다른 집계와 이벤트가 더 많을 때는 재지 않았다.
- PostgreSQL의 메모리.

## 넣을 때 꺼내 둔 뒤의 실제 표 (2026-12-24)

위의 결과로 "넣을 때 꺼내 둔 글자"를 골랐다. 넣는 쪽(Java)이 최상위 속성의 값을 `property_texts`, `decimal_properties`, `oversized_number_properties` 열에 넣는다. 클러스터의 표를 새 정의로 다시 만들고 1,309,012건을 다시 옮긴 뒤 `usage-store-cost.sh`로 쟀다. 절차는 [`deploy/kubernetes/README.md`](../../deploy/kubernetes/README.md)의 "표의 정의가 바뀌었을 때"에 있다.

- `usage-store-cost.sh`는 표를 만들지 않고 두 저장소를 읽기만 한다. PostgreSQL에는 `BillableMetricUsageRepository`가, ClickHouse에는 `ClickHouseMetricUsageStore`가 합을 낼 때 보내는 SQL과 같은 꼴을 보낸다. 줄(고객, 조합의 값)마다 합과 합의 소수 자릿수를 견주고, 다르면 1로 끝난다.

![다시 옮긴 뒤 두 저장소의 조회 시간](../../docs/transition/2026-12-25/figures/day6-usage-store.png)

| 저장소 | 답 | 조회 시간(ms, 세 번) | 메모리 |
| --- | --- | --- | --- |
| PostgreSQL | 기준(500줄) | 1,116, 1,124, 1,130(세 번씩의 가운데 값) | 재지 않음 |
| ClickHouse | 같다(값과 소수 자릿수까지) | 276, 288, 296(일곱 번씩의 중앙값) | 17~18MiB |

- 범위(소수 30자리, 정수부 37자리)를 넘는 숫자가 든 이벤트는 0건이다.
- 위의 사전 측정에서 "꺼내 둔 글자"는 194~199ms였다. 운영 조회는 그보다 0.09초쯤 더 든다. 조합을 묶는 기준 글자와 합의 소수 자릿수를 함께 내기 때문이다.
- 스크립트가 다른 답을 잡는지 확인했다. ClickHouse 쪽 합에 1을 더한 복사본으로 돌리면 다른 줄을 내고 1로 끝난다. 이 확인에서 다를 때만 지나는 줄의 변수 표기 잘못을 찾아 고쳤다.
- 옮기기가 아니라 이중 쓰기로 받는 이벤트도 새 열이 채워진다. 새 판에 20초 동안 부하(수집 초당 100건)를 걸어 받은 2,000건이 두 저장소에 모두 들어갔고 2,000건 모두 열이 차 있었다. 그 뒤 다시 견줘도 답이 같았다.
- 기존의 대조 스크립트(`measurements/dual-write/scripts/compare-stores.sh`)로 2026년 전체를 견주면 건수 1,309,012건, 견준 900줄 가운데 다른 줄이 0이다.

다시 옮기기에서 잰 것

| 잰 것 | 꺼내기 전(2026-12-23) | 꺼내 넣기(2026-12-24) |
| --- | --- | --- |
| 옮긴 속도(묶음 1,000건, 쉬지 않음) | 초당 약 13,900건(묶음마다 약 72ms) | 초당 약 13,400건(1,309,012건에 97.8초, 묶음마다 약 75ms) |
| 표의 크기(압축) | 47.5MiB | 65.6MiB |

- 늘어난 18.1MiB는 `property_texts` 16.5MiB, `decimal_properties` 1.3MiB, `oversized_number_properties` 0.04MiB다. `properties`는 25.2MiB로 그대로다.
- 옮긴 속도는 한 번씩 잰 값이다. 앞의 값은 [`backfill`](../backfill/README.md)에 있다.

## 합이 아닌 집계 다섯 (2026-12-24)

ClickHouse 구현이 count_distinct, first, last, median, percentile을 계산하게 된 뒤 `aggregation-cost.sh`로 쟀다. 이벤트 1,323,014건(이 가운데 `llm_request` 926,114건)이다. 고객과 `model` 조합별로 `input_tokens`를 집계한다. 백분위는 95로 쟀다. 다른 작업이 없을 때 두 차례 돌렸고, 견주려고 합(`usage-store-cost.sh`)도 같은 때에 쟀다.

- `aggregation-cost.sh`도 두 저장소를 읽기만 한다. 두 구현이 집계마다 쓰는 조건과 식을 손으로 옮겨 적은 것이다. 구현을 고치면 이 스크립트도 고쳐야 한다.
- median과 percentile은 ClickHouse 구현이 조회에서 자리의 아래 값, 위 값, 값의 수만 내고 사이를 메우는 계산은 Java가 한다. 그래서 이 스크립트는 그 셋을 견준다.

![집계마다 두 저장소의 조회 시간](../../docs/transition/2026-12-25/figures/day6-aggregations.png)

| 집계 | 답(500줄) | PostgreSQL(ms, 두 차례) | ClickHouse(ms, 두 차례) | ClickHouse의 메모리 |
| --- | --- | --- | --- | --- |
| sum(견줄 기준) | 같다 | 1,174, 1,191 | 287, 286 | 29\~31MiB |
| count_distinct | 같다 | 1,245, 1,175 | 324, 313 | 33MiB |
| first | 같다 | 1,186, 1,173 | 332, 332 | 32MiB |
| last | 같다 | 1,183, 1,174 | 354, 349 | 32\~33MiB |
| median | 같다 | 1,164, 1,174 | 375, 373 | 102\~103MiB |
| percentile 95 | 같다 | 1,177, 1,226 | 384, 389 | 102\~103MiB |

PostgreSQL은 세 번, ClickHouse는 일곱 번 잰 값의 중앙값이다.

- 다섯 집계 모두 ClickHouse가 3\~4배 빠르다. 합보다는 30\~100ms 더 든다.
- median과 percentile은 메모리를 세 배쯤 쓴다. 묶음마다 값을 모두 모아 정렬하기 때문이다. PostgreSQL 구현도 값을 모두 모은다(`array_agg`).
- first와 last는 발생 시각과 거래 번호를 더 읽는다. 합보다 45\~70ms 더 든다.

이 자료로 가를 수 있는 것과 없는 것

ClickHouse 쪽 식을 일부러 틀리게 바꾼 복사본으로 돌려, 스크립트가 다른 답을 잡는지 봤다.

| 틀리게 바꾼 것 | 스크립트의 답 |
| --- | --- |
| first가 마지막 값을 고른다 | 다르다 |
| 숫자를 글자 순서로 세운다(median, percentile) | 다르다 |
| 백분위 95를 94로 | 다르다 |
| 같은 숫자를 다른 값으로 센다(count_distinct) | 다르다 |
| 발생 시각이 같을 때 거래 번호를 견주는 방법을 바꾼다(first) | 같다(잡지 못함) |
| 자리의 위 값을 아래 값과 같게 집는다(percentile) | 같다(잡지 못함) |
| 값의 수에서 1을 빼지 않는다(percentile) | 같다(잡지 못함) |

- 잡지 못한 셋은 클러스터의 자료가 그 차이를 드러내지 않아서다. 같은 고객의 같은 시각 이벤트는 32묶음뿐이고, 같은 값이 많아(값은 2,800가지) 고객 100명 모두 백분위 95 자리의 아래 값과 위 값이 같다.
- 이 셋은 계약 시험(`MetricUsageStoreContractTest`)이 가른다. 거래 번호의 바이트 순서, 자리의 두 값 사이를 메우는 계산, 결과의 소수 자릿수를 두 구현에 같은 시험으로 확인한다.
- 그러므로 이 측정이 말하는 것은 "실제 131만 건에서 정렬, 대략의 자리, 값 세기가 같고 시간이 이만큼이다"까지다.
