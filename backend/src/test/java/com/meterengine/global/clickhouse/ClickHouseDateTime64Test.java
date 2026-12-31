package com.meterengine.global.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ClickHouseDateTime64Test {

  @Test
  void 담을_수_있는_시각은_그대로_쓴다() {
    assertThat(ClickHouseDateTime64.nearestTextOf(Instant.parse("2026-12-31T01:02:03.456789Z")))
        .isEqualTo("2026-12-31 01:02:03.456789");
  }

  @Test
  void 담을_수_없이_이른_시각은_담을_수_있는_처음으로_쓴다() {
    assertThat(ClickHouseDateTime64.nearestTextOf(Instant.parse("-4000-01-01T00:00:00Z")))
        .isEqualTo("1900-01-01 00:00:00.000000");
  }

  @Test
  void 담을_수_없이_늦은_시각은_담을_수_있는_끝으로_쓴다() {
    assertThat(ClickHouseDateTime64.nearestTextOf(Instant.parse("+200000-01-01T00:00:00Z")))
        .isEqualTo("2299-12-31 23:59:59.999999");
  }
}
