package com.meterengine.metric.service;

import com.meterengine.global.time.BillingMonth;
import com.meterengine.metric.dto.UsageDifference;
import com.meterengine.metric.dto.UsageReconciliationResult;
import com.meterengine.metric.entity.BillableMetric;
import com.meterengine.metric.repository.BillableMetricRepository;
import com.meterengine.metric.repository.MetricUsageStore;
import com.meterengine.metric.repository.UncomputableUsageException;
import com.meterengine.metric.repository.UsageComparison;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 이중 쓰기 기간에 두 저장소가 같은 사용량을 내는지 과금 미터마다 견준다. 기준은 응답에 쓰는 저장소다.
public class UsageReconciliation {

  // 사용량 저장소는 고객 목록이 없으면 모든 고객을 집계한다.
  private static final Collection<UUID> EVERY_CUSTOMER = null;
  // 고객이 많은 과금 미터가 통째로 갈리면 줄이 수천 개다. 어디서 갈렸는지 찾기 시작할 만큼만 로그에 둔다.
  private static final int LOGGED_DIFFERENCES = 10;
  private static final Logger logger = LoggerFactory.getLogger(UsageReconciliation.class);

  private final MetricUsageStore primary;
  private final MetricUsageStore shadow;
  private final BillableMetricRepository billableMetricRepository;

  public UsageReconciliation(
      MetricUsageStore primary,
      MetricUsageStore shadow,
      BillableMetricRepository billableMetricRepository) {
    this.primary = primary;
    this.shadow = shadow;
    this.billableMetricRepository = billableMetricRepository;
  }

  // settledAt 전에 받은 이벤트는 두 저장소에 모두 들어가 있다고 보고 그 달의 사용량을 견준다.
  public UsageReconciliationResult reconcile(YearMonth month, OffsetDateTime settledAt) {
    OffsetDateTime start = BillingMonth.start(month);
    OffsetDateTime end = BillingMonth.cutoff(month, settledAt);
    OffsetDateTime receivedBefore = receivedBefore(month, settledAt);
    return billableMetricRepository.findAll().stream()
        .map(metric -> compare(metric, start, end, receivedBefore))
        .reduce(UsageReconciliationResult.NOTHING_COMPARED, UsageReconciliationResult::plus);
  }

  // 집계 마감 시각 뒤에 받은 이벤트는 청구에 들어가지 않는다. 청구가 쓰는 것과 같은 사용량을 견준다.
  private static OffsetDateTime receivedBefore(YearMonth month, OffsetDateTime settledAt) {
    OffsetDateTime cutoff = BillableMetricUsageService.cutoffAt(month);
    return settledAt.isBefore(cutoff) ? settledAt : cutoff;
  }

  private UsageReconciliationResult compare(
      BillableMetric metric,
      OffsetDateTime start,
      OffsetDateTime end,
      OffsetDateTime receivedBefore) {
    List<UsageDifference> differences;
    try {
      differences =
          UsageComparison.differences(
              primary.aggregate(metric, start, end, receivedBefore, EVERY_CUSTOMER),
              shadow.aggregate(metric, start, end, receivedBefore, EVERY_CUSTOMER));
    } catch (UncomputableUsageException uncomputable) {
      logger.info("사용량을 견줄 수 없다. {} {}: {}", nameOf(metric), start, uncomputable.getMessage());
      return UsageReconciliationResult.ONE_UNCOMPUTABLE;
    } catch (RuntimeException failure) {
      // 과금 미터 하나의 고장으로 멈추면 나머지에 다른 곳이 있는지 알 수 없다.
      logger.warn("사용량을 견주지 못했다. {} {}", nameOf(metric), start, failure);
      return UsageReconciliationResult.ONE_FAILED;
    }
    if (differences.isEmpty()) {
      return UsageReconciliationResult.ONE_SAME;
    }
    logger.warn(
        "두 저장소의 사용량이 다르다. {} {} 다른 줄 {}개, 앞의 {}개: {}",
        nameOf(metric),
        start,
        differences.size(),
        Math.min(differences.size(), LOGGED_DIFFERENCES),
        differences.stream().limit(LOGGED_DIFFERENCES).toList());
    return UsageReconciliationResult.ONE_DIFFERENT;
  }

  // 식별자 객체를 그대로 찍으면 해시만 남아 어느 과금 미터인지 알 수 없다.
  private static String nameOf(BillableMetric metric) {
    return "과금 미터 %s(도입사 %s)".formatted(metric.getCode(), metric.getOrganizationId());
  }
}
