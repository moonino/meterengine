package com.meterengine.event.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.meterengine.event.repository.EventStoreStage;
import com.meterengine.event.repository.EventStoreStageCache;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class EventStoreStageMetricsTest {

  private final EventStoreStageCache eventStoreStageCache = mock(EventStoreStageCache.class);
  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

  @Test
  void 이_서버가_읽은_단계의_번호를_지표로_낸다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.DUAL_WRITE);

    new EventStoreStageMetrics(meterRegistry, eventStoreStageCache);

    assertThat(meterRegistry.get(EventStoreStageMetrics.STAGE_GAUGE_NAME).gauge().value())
        .isEqualTo(EventStoreStage.DUAL_WRITE.number());
  }
}
