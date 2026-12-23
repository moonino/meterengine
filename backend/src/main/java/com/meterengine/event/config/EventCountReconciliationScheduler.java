package com.meterengine.event.config;

import com.meterengine.event.dto.EventCountComparison;
import com.meterengine.event.dto.EventCountDifference;
import com.meterengine.event.repository.EventStoreStageCache;
import com.meterengine.event.service.EventCountReconciliation;
import com.meterengine.scheduling.dto.ScheduledJobResult;
import com.meterengine.scheduling.service.ScheduledJobRunService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 운영 현황과 경보에 올리는 업무 작업이 아니라 전환 기간의 점검이라 register하지 않고 슬롯과 실행 기록만 쓴다.
@Component
@ConditionalOnBooleanProperty(name = "meterengine.scheduling.enabled", matchIfMissing = true)
public class EventCountReconciliationScheduler {

  private static final Logger logger =
      LoggerFactory.getLogger(EventCountReconciliationScheduler.class);
  private static final String JOB_NAME = "event_count_reconciliation";
  // 받은 이벤트가 두 저장소에 모두 들어갈 때까지의 여유다. 컨슈머는 PostgreSQL에 넣은 뒤 ClickHouse에 넣고, 실패하면 다시 시도한다.
  private static final Duration SETTLING_MARGIN = Duration.ofMinutes(5);

  private final ScheduledJobRunService scheduledJobRunService;
  private final EventCountReconciliation eventCountReconciliation;
  private final EventStoreStageCache eventStoreStageCache;
  private final Clock clock;

  EventCountReconciliationScheduler(
      ScheduledJobRunService scheduledJobRunService,
      EventCountReconciliation eventCountReconciliation,
      EventStoreStageCache eventStoreStageCache,
      Clock clock) {
    this.scheduledJobRunService = scheduledJobRunService;
    this.eventCountReconciliation = eventCountReconciliation;
    this.eventStoreStageCache = eventStoreStageCache;
    this.clock = clock;
  }

  @Scheduled(
      cron = "${meterengine.event.count-reconciliation-cron:0 30 4 * * *}",
      zone = "Asia/Seoul")
  public void reconcile() {
    if (!eventStoreStageCache.current().writesToClickHouse()) {
      return;
    }
    OffsetDateTime slot = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES);
    scheduledJobRunService.run(JOB_NAME, slot, () -> reconcileUntil(slot));
  }

  private ScheduledJobResult reconcileUntil(OffsetDateTime slot) {
    EventCountComparison comparison =
        eventCountReconciliation.compare(receivedFrom(slot), settledBefore(slot));
    comparison.differences().forEach(EventCountReconciliationScheduler::warn);
    int differentScopes = comparison.differences().size();
    return new ScheduledJobResult(
        comparison.comparedScopes() - differentScopes, 0, differentScopes);
  }

  // 다른 곳이 있었던 회차의 구간은 다음 회차가 다시 견준다. 다른 곳 없이 끝난 회차가 견준 끝에서 이어 간다.
  private Instant receivedFrom(OffsetDateTime slot) {
    return scheduledJobRunService
        .watermark(JOB_NAME, slot)
        .map(EventCountReconciliationScheduler::settledBefore)
        .orElse(Instant.EPOCH);
  }

  private static Instant settledBefore(OffsetDateTime slot) {
    return slot.toInstant().minus(SETTLING_MARGIN);
  }

  private static void warn(EventCountDifference difference) {
    logger.warn(
        "event count differs between stores: organization_id={}, environment_scope_id={},"
            + " postgres={}, clickhouse={}",
        difference.scope().organizationId(),
        difference.scope().environmentScopeId(),
        difference.primaryCount(),
        difference.shadowCount());
  }
}
