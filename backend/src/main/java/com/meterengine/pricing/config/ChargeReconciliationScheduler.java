package com.meterengine.pricing.config;

import com.meterengine.event.api.EventStoreTransition;
import com.meterengine.global.time.BillingMonth;
import com.meterengine.metric.dto.ReconciliationResult;
import com.meterengine.pricing.service.ChargeReconciliation;
import com.meterengine.scheduling.dto.ScheduledJobResult;
import com.meterengine.scheduling.service.ScheduledJobRunService;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 운영 현황과 경보에 올리는 업무 작업이 아니라 전환 기간의 점검이라 register하지 않고 슬롯과 실행 기록만 쓴다.
@Component
@ConditionalOnBooleanProperty(name = "meterengine.scheduling.enabled", matchIfMissing = true)
public class ChargeReconciliationScheduler {

  private static final String JOB_NAME = "charge_reconciliation";
  // 받은 이벤트가 두 저장소에 모두 들어갈 때까지의 여유다. 이벤트 수, 사용량을 견주는 작업과 같은 값이다.
  private static final Duration SETTLING_MARGIN = Duration.ofMinutes(5);

  private final ScheduledJobRunService scheduledJobRunService;
  private final ChargeReconciliation chargeReconciliation;
  private final EventStoreTransition eventStoreTransition;
  private final Clock clock;

  ChargeReconciliationScheduler(
      ScheduledJobRunService scheduledJobRunService,
      ChargeReconciliation chargeReconciliation,
      EventStoreTransition eventStoreTransition,
      Clock clock) {
    this.scheduledJobRunService = scheduledJobRunService;
    this.chargeReconciliation = chargeReconciliation;
    this.eventStoreTransition = eventStoreTransition;
    this.clock = clock;
  }

  @Scheduled(
      cron = "${meterengine.pricing.charge-reconciliation-cron:0 50 4 * * *}",
      zone = "Asia/Seoul")
  public void reconcile() {
    if (!eventStoreTransition.writesToClickHouse()) {
      return;
    }
    OffsetDateTime slot = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES);
    scheduledJobRunService.run(JOB_NAME, slot, () -> reconcileUntil(slot));
  }

  // 지난달의 청구서는 집계 마감 시각까지 들어온 사용량으로 확정한다. 그래서 두 달을 견준다.
  private ScheduledJobResult reconcileUntil(OffsetDateTime slot) {
    OffsetDateTime settledAt = slot.minus(SETTLING_MARGIN);
    YearMonth thisMonth = YearMonth.from(settledAt.atZoneSameInstant(BillingMonth.ZONE));
    ReconciliationResult result =
        chargeReconciliation
            .reconcile(thisMonth.minusMonths(1), settledAt)
            .plus(chargeReconciliation.reconcile(thisMonth, settledAt));
    return new ScheduledJobResult(
        result.sameCount(),
        result.uncomputableCount(),
        result.differentCount() + result.failedCount());
  }
}
