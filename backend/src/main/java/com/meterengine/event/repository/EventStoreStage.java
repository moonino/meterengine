package com.meterengine.event.repository;

import java.util.Arrays;

// 이벤트 저장소를 PostgreSQL에서 ClickHouse로 옮기는 단계다. 코드가 아는 단계만 둔다.
public enum EventStoreStage {
  BEFORE_TRANSITION(0),
  DUAL_WRITE(1),
  SHADOW_READ(2),
  READ_CUTOVER(3),
  // 이 단계부터 받은 이벤트는 PostgreSQL에 없다. 3으로 되돌려도 그 이벤트는 채워지지 않는다.
  CLICKHOUSE_ONLY(4);

  private final int number;

  EventStoreStage(int number) {
    this.number = number;
  }

  // 모르는 단계를 아는 단계처럼 다루면 쓰는 곳이 틀어진다. 새 단계는 그 단계를 아는 코드를 올린 뒤에 켠다.
  public static EventStoreStage of(int number) {
    return Arrays.stream(values())
        .filter(stage -> stage.number == number)
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("이 서버가 모르는 이벤트 저장소 단계다: " + number));
  }

  public int number() {
    return number;
  }

  public boolean writesToClickHouse() {
    return this != BEFORE_TRANSITION;
  }

  public boolean writesToPostgres() {
    return this != CLICKHOUSE_ONLY;
  }

  public boolean writesToBothStores() {
    return writesToPostgres() && writesToClickHouse();
  }

  public boolean shadowsReads() {
    return this == SHADOW_READ || this == READ_CUTOVER;
  }

  public boolean readsFromClickHouse() {
    return this == READ_CUTOVER || this == CLICKHOUSE_ONLY;
  }
}
