package com.meterengine.global.clickhouse;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

// DateTime64(6, 'UTC') 열과 매개변수에 보내는 글자를 만든다.
public final class ClickHouseDateTime64 {

  private static final DateTimeFormatter MICROSECONDS_IN_UTC =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS").withZone(ZoneOffset.UTC);

  // DateTime64(6)이 정확히 담는 처음과 끝이다.
  private static final Instant EARLIEST = Instant.parse("1900-01-01T00:00:00Z");
  private static final Instant LATEST = Instant.parse("2299-12-31T23:59:59.999999Z");

  private ClickHouseDateTime64() {}

  public static String textOf(Instant instant) {
    return MICROSECONDS_IN_UTC.format(instant);
  }

  // 조회 구간의 끝처럼 담을 수 없는 시각이 올 수 있는 곳에 쓴다. 넣는 값에 쓰면 시각이 바뀐다.
  public static String nearestTextOf(Instant instant) {
    if (instant.isBefore(EARLIEST)) {
      return textOf(EARLIEST);
    }
    return textOf(instant.isAfter(LATEST) ? LATEST : instant);
  }
}
