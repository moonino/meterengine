-- 이미 쌓인 이벤트를 ClickHouse로 옮기는 작업이 어디까지 했는지 적는 한 줄이다. 멈췄다 다시 돌 때 여기서 이어 간다.
CREATE TABLE event_backfill (
  id                        SMALLINT NOT NULL DEFAULT 1,
  -- 받은 시각이 이보다 앞인 이벤트만 옮긴다. 그 뒤에 받은 이벤트는 이중 쓰기가 넣는다.
  received_end_at           TIMESTAMPTZ NOT NULL,
  -- 마지막으로 옮긴 이벤트의 키다. 하나도 옮기지 않았으면 비어 있다.
  last_organization_id      UUID,
  last_environment_scope_id UUID,
  last_transaction_id       VARCHAR,
  read_count                BIGINT NOT NULL DEFAULT 0,
  inserted_count            BIGINT NOT NULL DEFAULT 0,
  started_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
  finished_at               TIMESTAMPTZ,

  CONSTRAINT event_backfill_pk PRIMARY KEY (id),

  -- 줄이 둘이면 어느 자리에서 이어 갈지 정할 수 없다.
  CONSTRAINT event_backfill_id_check CHECK (id = 1),

  CONSTRAINT event_backfill_last_key_check CHECK (
    num_nonnulls(last_organization_id, last_environment_scope_id, last_transaction_id) IN (0, 3))
);
