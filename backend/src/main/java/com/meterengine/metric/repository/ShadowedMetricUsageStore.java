package com.meterengine.metric.repository;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.UsageDifference;
import com.meterengine.metric.entity.BillableMetric;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

// 응답은 기준 저장소의 값으로 한다. 그림자 조회를 켜면 같은 집계를 견주는 저장소에서도 내어 다른 줄을 기록한다.
public class ShadowedMetricUsageStore implements MetricUsageStore {

  private final MetricUsageStore primary;
  private final MetricUsageStore shadow;
  private final ShadowReadSwitch shadowReadSwitch;
  private final ShadowReadRecorder shadowReadRecorder;

  public ShadowedMetricUsageStore(
      MetricUsageStore primary,
      MetricUsageStore shadow,
      ShadowReadSwitch shadowReadSwitch,
      ShadowReadRecorder shadowReadRecorder) {
    this.primary = primary;
    this.shadow = shadow;
    this.shadowReadSwitch = shadowReadSwitch;
    this.shadowReadRecorder = shadowReadRecorder;
  }

  @Override
  public AggregatedQuantities aggregate(
      BillableMetric metric,
      OffsetDateTime start,
      OffsetDateTime end,
      OffsetDateTime receivedBefore,
      Collection<UUID> customerIds) {
    AggregatedQuantities primaryQuantities =
        primary.aggregate(metric, start, end, receivedBefore, customerIds);
    if (shadowReadSwitch.isOn()) {
      compareWithShadow(primaryQuantities, metric, start, end, receivedBefore, customerIds);
    }
    return primaryQuantities;
  }

  private void compareWithShadow(
      AggregatedQuantities primaryQuantities,
      BillableMetric metric,
      OffsetDateTime start,
      OffsetDateTime end,
      OffsetDateTime receivedBefore,
      Collection<UUID> customerIds) {
    List<UsageDifference> differences;
    try {
      differences =
          UsageComparison.differences(
              primaryQuantities, shadow.aggregate(metric, start, end, receivedBefore, customerIds));
    } catch (UncomputableUsageException uncomputable) {
      shadowReadRecorder.recordUncomputable(metric, uncomputable);
      return;
    } catch (RuntimeException shadowFailure) {
      // 견주는 저장소는 아직 응답의 근거가 아니다. 그쪽 조회나 견주기가 실패해도 기준 저장소의 답은 나가야 한다.
      shadowReadRecorder.recordFailure(metric, shadowFailure);
      return;
    }
    shadowReadRecorder.recordComparison(metric, differences);
  }
}
