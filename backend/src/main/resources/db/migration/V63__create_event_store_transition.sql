-- 이벤트 저장소를 옮기는 동안 지금 어느 단계인지 적는 한 줄이다. 서버가 몇 초마다 다시 읽으므로 값을 바꾸면 배포 없이 쓰는 곳이 바뀐다.
CREATE TABLE event_store_transition (
  id         SMALLINT NOT NULL DEFAULT 1,
  stage      SMALLINT NOT NULL DEFAULT 0,
  changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT event_store_transition_pk PRIMARY KEY (id),

  -- 줄이 둘이면 서버마다 다른 단계를 읽을 수 있다.
  CONSTRAINT event_store_transition_id_check CHECK (id = 1),

  -- 0 전환 전, 1 이중 쓰기, 2 그림자 조회, 3 읽기 전환, 4 쓰기 중단.
  CONSTRAINT event_store_transition_stage_check CHECK (stage BETWEEN 0 AND 4)
);

INSERT INTO event_store_transition (id, stage) VALUES (1, 0);
