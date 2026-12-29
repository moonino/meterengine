package com.meterengine.scheduling.service;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

public final class ScheduledSlot {

  private static final Duration HALF_MINUTE = Duration.ofSeconds(30);

  private ScheduledSlot() {}

  // 타이머는 정각보다 수십 밀리초 일찍 울리기도 한다. 지금 시각을 자르면 한 분 앞이 슬롯이 되어 정각 뒤에 울린 인스턴스와 슬롯이 갈린다.
  public static OffsetDateTime nearestMinute(Clock clock) {
    return OffsetDateTime.now(clock).plus(HALF_MINUTE).truncatedTo(ChronoUnit.MINUTES);
  }
}
