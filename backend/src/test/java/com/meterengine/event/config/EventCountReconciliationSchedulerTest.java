package com.meterengine.event.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.event.dto.EventCountComparison;
import com.meterengine.event.dto.EventCountDifference;
import com.meterengine.event.dto.EventScope;
import com.meterengine.event.repository.EventStoreStage;
import com.meterengine.event.repository.EventStoreStageCache;
import com.meterengine.event.service.EventCountReconciliation;
import com.meterengine.scheduling.dto.ScheduledJobResult;
import com.meterengine.scheduling.service.ScheduledJobRunService;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class EventCountReconciliationSchedulerTest {

  private static final String JOB_NAME = "event_count_reconciliation";
  private static final OffsetDateTime SLOT = OffsetDateTime.parse("2026-12-24T19:30Z");
  private static final Instant SLOT_MINUS_MARGIN = Instant.parse("2026-12-24T19:25:00Z");
  private static final OffsetDateTime LAST_CLEAN_SLOT = OffsetDateTime.parse("2026-12-23T19:30Z");
  private static final Instant LAST_CLEAN_SLOT_MINUS_MARGIN = Instant.parse("2026-12-23T19:25:00Z");
  private static final EventCountComparison NOTHING_COMPARED =
      new EventCountComparison(0, List.of());

  private final ScheduledJobRunService scheduledJobRunService = mock(ScheduledJobRunService.class);
  private final EventCountReconciliation eventCountReconciliation =
      mock(EventCountReconciliation.class);
  private final EventStoreStageCache eventStoreStageCache = mock(EventStoreStageCache.class);
  private final EventCountReconciliationScheduler scheduler =
      new EventCountReconciliationScheduler(
          scheduledJobRunService,
          eventCountReconciliation,
          eventStoreStageCache,
          Clock.fixed(Instant.parse("2026-12-24T19:29:59.971Z"), ZoneOffset.UTC));

  @Test
  void ClickHouse에_쓰지_않는_단계에서는_견주지_않는다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.BEFORE_TRANSITION);

    scheduler.reconcile();

    verifyNoInteractions(scheduledJobRunService, eventCountReconciliation);
  }

  @Test
  void PostgreSQL에_쓰기를_멈춘_단계에서는_견주지_않는다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.CLICKHOUSE_ONLY);

    scheduler.reconcile();

    verifyNoInteractions(scheduledJobRunService, eventCountReconciliation);
  }

  @Test
  void 정각_직전에_울려도_그_정각을_슬롯으로_실행기를_거친다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.DUAL_WRITE);

    scheduler.reconcile();

    verify(scheduledJobRunService).run(eq(JOB_NAME), eq(SLOT), any());
  }

  @Test
  void 수가_같은_곳은_처리로_다른_곳은_실패로_센다() {
    EventCountDifference difference =
        new EventCountDifference(new EventScope(UUID.randomUUID(), UUID.randomUUID()), 5L, 4L);
    when(eventCountReconciliation.compare(any(), any()))
        .thenReturn(new EventCountComparison(3, List.of(difference)));

    ScheduledJobResult result = resultOfRun();

    assertThat(result).isEqualTo(new ScheduledJobResult(2, 0, 1));
  }

  // 방금 받은 이벤트는 한쪽에만 들어가 있을 수 있다.
  @Test
  void 슬롯에서_여유를_뺀_시각까지_받은_이벤트만_견준다() {
    when(eventCountReconciliation.compare(any(), any())).thenReturn(NOTHING_COMPARED);

    resultOfRun();

    verify(eventCountReconciliation).compare(any(), eq(SLOT_MINUS_MARGIN));
  }

  @Test
  void 다른_곳_없이_끝난_적이_있으면_그때_견준_끝부터_견준다() {
    when(scheduledJobRunService.watermark(JOB_NAME, SLOT)).thenReturn(Optional.of(LAST_CLEAN_SLOT));
    when(eventCountReconciliation.compare(any(), any())).thenReturn(NOTHING_COMPARED);

    resultOfRun();

    verify(eventCountReconciliation).compare(eq(LAST_CLEAN_SLOT_MINUS_MARGIN), any());
  }

  @Test
  void 다른_곳_없이_끝난_적이_없으면_처음부터_견준다() {
    when(scheduledJobRunService.watermark(JOB_NAME, SLOT)).thenReturn(Optional.empty());
    when(eventCountReconciliation.compare(any(), any())).thenReturn(NOTHING_COMPARED);

    resultOfRun();

    verify(eventCountReconciliation).compare(eq(Instant.EPOCH), any());
  }

  // 실행기가 슬롯을 잡았을 때처럼 넘겨받은 작업을 바로 돌려 결과를 꺼낸다.
  private ScheduledJobResult resultOfRun() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.DUAL_WRITE);
    AtomicReference<ScheduledJobResult> result = new AtomicReference<>();
    doAnswer(
            invocation -> {
              Supplier<ScheduledJobResult> job = invocation.getArgument(2);
              result.set(job.get());
              return null;
            })
        .when(scheduledJobRunService)
        .run(eq(JOB_NAME), eq(SLOT), any());
    scheduler.reconcile();
    return result.get();
  }
}
