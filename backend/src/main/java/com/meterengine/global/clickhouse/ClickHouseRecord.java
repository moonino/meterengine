package com.meterengine.global.clickhouse;

import java.time.Instant;
import java.util.UUID;

// 조회 결과의 한 행에서 열 값을 꺼낸다.
public interface ClickHouseRecord {

  UUID uuid(String column);

  String string(String column);

  long integer(String column);

  Instant instant(String column);
}
