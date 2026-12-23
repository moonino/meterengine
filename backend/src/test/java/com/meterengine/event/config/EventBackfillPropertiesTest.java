package com.meterengine.event.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class EventBackfillPropertiesTest {

  private static final int BATCH_SIZE = 1000;
  private static final Duration PAUSE = Duration.ofMillis(100);

  @Test
  void 묶음_크기가_1보다_작으면_만들_수_없다() {
    assertThatThrownBy(() -> new EventBackfillProperties(0, PAUSE))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("batch-size");
  }

  @Test
  void 쉬는_시간이_음수면_만들_수_없다() {
    assertThatThrownBy(() -> new EventBackfillProperties(BATCH_SIZE, Duration.ofMillis(-1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("pause");
  }
}
