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

  @Test
  void 전환_전_단계에서는_ClickHouse에_쓰지_않는다고_답한다() {
    when(eventStoreStageRepository.find()).thenReturn(EventStoreStage.BEFORE_TRANSITION);

    assertThat(eventStoreStageCache.writesToClickHouse()).isFalse();
  }

  @Test
  void 이중_쓰기_단계에서는_ClickHouse에_쓴다고_답한다() {
    when(eventStoreStageRepository.find()).thenReturn(EventStoreStage.DUAL_WRITE);

    assertThat(eventStoreStageCache.writesToClickHouse()).isTrue();
  }

  @Test
  void 이중_쓰기_단계에서는_그림자_조회를_하지_않는다고_답한다() {
    when(eventStoreStageRepository.find()).thenReturn(EventStoreStage.DUAL_WRITE);

    assertThat(eventStoreStageCache.shadowsReads()).isFalse();
  }

  @Test
  void 그림자_조회_단계에서는_그림자_조회를_한다고_답한다() {
    when(eventStoreStageRepository.find()).thenReturn(EventStoreStage.SHADOW_READ);

    assertThat(eventStoreStageCache.shadowsReads()).isTrue();
  }

  @Test
  void 그림자_조회_단계에서는_ClickHouse에서_읽지_않는다고_답한다() {
    when(eventStoreStageRepository.find()).thenReturn(EventStoreStage.SHADOW_READ);

    assertThat(eventStoreStageCache.readsFromClickHouse()).isFalse();
  }

  @Test
  void 읽기_전환_단계에서는_ClickHouse에서_읽는다고_답한다() {
    when(eventStoreStageRepository.find()).thenReturn(EventStoreStage.READ_CUTOVER);

    assertThat(eventStoreStageCache.readsFromClickHouse()).isTrue();
  }
}
