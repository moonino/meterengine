package com.meterengine.global.clickhouse;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

// DateTime64(6, 'UTC') 열과 매개변수에 보내는 글자를 만든다.
public final class ClickHouseDateTime64 {

  private static final DateTimeFormatter MICROSECONDS_IN_UTC =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS").withZone(ZoneOffset.UTC);

  private ClickHouseDateTime64() {}

  public static String textOf(Instant instant) {
    return MICROSECONDS_IN_UTC.format(instant);
  }
}
