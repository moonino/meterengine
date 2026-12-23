package com.meterengine.event.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// 옮기는 속도는 묶음 크기와 쉬는 시간으로 정한다. 쉬는 시간이 0이면 쉬지 않고 옮긴다.
@ConfigurationProperties("meterengine.event.backfill")
public record EventBackfillProperties(
    @DefaultValue("1000") int batchSize, @DefaultValue("100ms") Duration pause) {

  private static final int SMALLEST_BATCH_SIZE = 1;

  public EventBackfillProperties {
    if (batchSize < SMALLEST_BATCH_SIZE) {
      throw new IllegalArgumentException(
          "meterengine.event.backfill.batch-size는 1 이상이어야 한다: " + batchSize);
    }
    if (pause.isNegative()) {
      throw new IllegalArgumentException("meterengine.event.backfill.pause는 0 이상이어야 한다: " + pause);
    }
  }
}
