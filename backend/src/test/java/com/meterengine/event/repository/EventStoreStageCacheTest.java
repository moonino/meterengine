package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.meterengine.TestClock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EventStoreStageCacheTest {

  private static final OffsetDateTime FIRST_READ_AT =
      OffsetDateTime.of(2026, 12, 23, 9, 0, 0, 0, ZoneOffset.UTC);
  private static final Duration ONE_MILLISECOND = Duration.ofMillis(1);

  private final EventStoreStageRepository eventStoreStageRepository =
      mock(EventStoreStageRepository.class);
  private final TestClock clock = new TestClock();
  private final EventStoreStageCache eventStoreStageCache =
      new EventStoreStageCache(eventStoreStageRepository, clock);

  @BeforeEach
  void startBeforeTransition() {
    clock.fix(FIRST_READ_AT);
    when(eventStoreStageRepository.find()).thenReturn(EventStoreStage.BEFORE_TRANSITION);
  }

  @Test
  void 처음_물으면_표에서_읽는다() {
    assertThat(eventStoreStageCache.current()).isEqualTo(EventStoreStage.BEFORE_TRANSITION);
  }

  @Test
  void 다시_읽는_간격_안에서는_표를_다시_읽지_않는다() {
    eventStoreStageCache.current();
    clock.fix(FIRST_READ_AT.plus(EventStoreStageCache.REFRESH_INTERVAL).minus(ONE_MILLISECOND));

    eventStoreStageCache.current();

    verify(eventStoreStageRepository, times(1)).find();
  }

  @Test
  void 다시_읽는_간격이_지나면_바뀐_단계를_돌려준다() {
    eventStoreStageCache.current();
    when(eventStoreStageRepository.find()).thenReturn(EventStoreStage.DUAL_WRITE);
    clock.fix(FIRST_READ_AT.plus(EventStoreStageCache.REFRESH_INTERVAL));

    assertThat(eventStoreStageCache.current()).isEqualTo(EventStoreStage.DUAL_WRITE);
  }
}
