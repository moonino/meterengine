package com.meterengine.metric.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.event.api.EventStoreTransition;
import com.meterengine.metric.dto.UsageReconciliationResult;
import com.meterengine.metric.service.UsageReconciliation;
import com.meterengine.scheduling.dto.ScheduledJobResult;
import com.meterengine.scheduling.service.ScheduledJobRunService;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class UsageReconciliationSchedulerTest {

  private static final String JOB_NAME = "usage_reconciliation";
  // 2027-01-01 04:40 KST다. 여유를 뺀 시각은 UTC로는 12월이고 청구 시간대로는 1월이다.
  private static final Instant NOW = Instant.parse("2026-12-31T19:40:12Z");
  private static final OffsetDateTime SLOT = OffsetDateTime.parse("2026-12-31T19:40Z");
  private static final OffsetDateTime SLOT_MINUS_MARGIN = OffsetDateTime.parse("2026-12-31T19:35Z");
  private static final YearMonth THIS_MONTH = YearMonth.of(2027, 1);
  private static final YearMonth LAST_MONTH = YearMonth.of(2026, 12);
  private static final UsageReconciliationResult NOTHING_COMPARED =
      new UsageReconciliationResult(0, 0, 0, 0);

  private final ScheduledJobRunService scheduledJobRunService = mock(ScheduledJobRunService.class);
  private final UsageReconciliation usageReconciliation = mock(UsageReconciliation.class);
  private final EventStoreTransition eventStoreTransition = mock(EventStoreTransition.class);
  private final UsageReconciliationScheduler scheduler =
      new UsageReconciliationScheduler(
          scheduledJobRunService,
          usageReconciliation,
          eventStoreTransition,
          Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void ClickHouse에_쓰지_않는_단계에서는_견주지_않는다() {
    when(eventStoreTransition.writesToClickHouse()).thenReturn(false);

    scheduler.reconcile();

    verifyNoInteractions(scheduledJobRunService, usageReconciliation);
  }

  @Test
  void 분_단위로_자른_슬롯으로_실행기를_거친다() {
    when(eventStoreTransition.writesToClickHouse()).thenReturn(true);

    scheduler.reconcile();

    verify(scheduledJobRunService).run(eq(JOB_NAME), eq(SLOT), any());
  }

  // 방금 받은 이벤트는 한쪽에만 들어가 있을 수 있다.
  @Test
  void 슬롯에서_여유를_뺀_시각으로_이번_달을_견준다() {
    when(usageReconciliation.reconcile(any(), any())).thenReturn(NOTHING_COMPARED);

    resultOfRun();

    verify(usageReconciliation).reconcile(THIS_MONTH, SLOT_MINUS_MARGIN);
  }

  // 지난달의 사용량은 집계 마감 시각까지 더 들어오고, 그 값으로 청구서를 확정한다.
  @Test
  void 지난달도_견준다() {
    when(usageReconciliation.reconcile(any(), any())).thenReturn(NOTHING_COMPARED);

    resultOfRun();

    verify(usageReconciliation).reconcile(LAST_MONTH, SLOT_MINUS_MARGIN);
  }

  @Test
  void 같은_것은_처리로_견줄_수_없는_것은_건너뜀으로_다르거나_실패한_것은_실패로_센다() {
    when(usageReconciliation.reconcile(eq(THIS_MONTH), any()))
        .thenReturn(new UsageReconciliationResult(7, 2, 3, 5));
    when(usageReconciliation.reconcile(eq(LAST_MONTH), any())).thenReturn(NOTHING_COMPARED);

    assertThat(resultOfRun()).isEqualTo(new ScheduledJobResult(7, 3, 7));
  }

  @Test
  void 두_달의_결과를_더한다() {
    when(usageReconciliation.reconcile(eq(THIS_MONTH), any()))
        .thenReturn(new UsageReconciliationResult(1, 0, 0, 0));
    when(usageReconciliation.reconcile(eq(LAST_MONTH), any()))
        .thenReturn(new UsageReconciliationResult(10, 100, 1000, 0));

    assertThat(resultOfRun()).isEqualTo(new ScheduledJobResult(11, 1000, 100));
  }

  // 실행기가 슬롯을 잡았을 때처럼 넘겨받은 작업을 바로 돌려 결과를 꺼낸다.
  private ScheduledJobResult resultOfRun() {
    when(eventStoreTransition.writesToClickHouse()).thenReturn(true);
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
