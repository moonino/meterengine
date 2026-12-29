package com.meterengine.scheduling.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ScheduledSlotTest {

  private static final OffsetDateTime HALF_PAST = OffsetDateTime.parse("2026-12-27T19:30Z");

  // 12월 28일 새벽에 타이머가 0.03초 일찍 울려 슬롯이 19:29로 남았다.
  @Test
  void 정각_직전에_울려도_그_정각을_슬롯으로_쓴다() {
    assertThat(ScheduledSlot.nearestMinute(clockAt("2026-12-27T19:29:59.971Z")))
        .isEqualTo(HALF_PAST);
  }

  @Test
  void 정각_뒤에_울리면_그_정각을_슬롯으로_쓴다() {
    assertThat(ScheduledSlot.nearestMinute(clockAt("2026-12-27T19:30:00.172Z")))
        .isEqualTo(HALF_PAST);
  }

  private static Clock clockAt(String instant) {
    return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
  }
}
