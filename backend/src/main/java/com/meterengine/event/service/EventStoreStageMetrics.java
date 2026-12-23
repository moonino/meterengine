package com.meterengine.event.service;

import com.meterengine.event.repository.EventStoreStageCache;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

// 단계를 바꾼 뒤 모든 서버가 새 단계를 읽었는지 서버마다 확인할 수 있게 한다.
@Component
public class EventStoreStageMetrics {

  static final String STAGE_GAUGE_NAME = "meterengine.event.store.stage";

  EventStoreStageMetrics(MeterRegistry meterRegistry, EventStoreStageCache eventStoreStageCache) {
    Gauge.builder(STAGE_GAUGE_NAME, eventStoreStageCache, cache -> cache.current().number())
        .description("이 서버가 마지막으로 읽은 이벤트 저장소 전환 단계의 번호")
        .register(meterRegistry);
  }
}
