-- 열은 PostgreSQL의 event 표와 같다. 정렬 키를 그 기본 키와 같게 두어 같은 번호의 행이 병합 때 하나로 합쳐진다.
CREATE TABLE IF NOT EXISTS event
(
    organization_id      UUID,
    environment_scope_id UUID,
    transaction_id       String,
    customer_id          UUID,
    type                 LowCardinality(String),
    -- 받은 JSON 글자 그대로 둔다. 숫자로 바꿔 넣으면 금액 계산에 쓰는 자릿수가 바뀐다.
    properties           String,
    -- 최상위 속성마다 값의 JSON 글자다. 넣는 쪽이 꺼낸다. ClickHouse의 JSON 함수는 숫자를 실수로 거쳐 자릿수가 바뀐다.
    property_texts              Map(LowCardinality(String), String),
    -- 값이 Decimal(76, 30)으로 계산할 수 있는 숫자인 속성의 이름이다. 합이 넘치지 않게 정수부는 37자리까지다.
    decimal_properties          Array(LowCardinality(String)),
    -- 숫자이지만 위의 범위를 넘는 속성의 이름이다. 이 속성의 집계는 ClickHouse에서 계산하지 않는다.
    oversized_number_properties Array(LowCardinality(String)),
    occurred_at          DateTime64(6, 'UTC'),
    received_at          DateTime64(6, 'UTC'),
    environment_id       Nullable(UUID),
    request_id           Nullable(UUID),
    actor_type           LowCardinality(Nullable(String)),
    actor_id             Nullable(UUID)
)
ENGINE = ReplacingMergeTree
PARTITION BY toYYYYMM(occurred_at)
ORDER BY (organization_id, environment_scope_id, transaction_id)
