package com.meterengine.metric.repository;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.UsageDifference;
import com.meterengine.metric.entity.BillableMetric;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

// 응답은 기준 저장소의 값으로 한다. 그림자 조회를 켜면 같은 집계를 견주는 저장소에서도 내어 다른 줄을 기록한다.
// 견주기는 일꾼에게 맡기고 바로 응답한다. 견주는 저장소가 느리거나 멈춰도 응답 시간은 그대로다.
// 처음 견줘 다르면 바로 다름으로 치지 않고, 조금 뒤에 두 저장소에 다시 물어 그때도 다른 것만 다름으로 기록한다.
public class ShadowedMetricUsageStore implements MetricUsageStore {

  private final MetricUsageStore primary;
  private final MetricUsageStore shadow;
  private final ShadowReadSwitch shadowReadSwitch;
  private final ShadowReadRecorder shadowReadRecorder;
  private final ShadowReadWorkers shadowReadWorkers;
  private final Clock clock;

  public ShadowedMetricUsageStore(
      MetricUsageStore primary,
      MetricUsageStore shadow,
      ShadowReadSwitch shadowReadSwitch,
      ShadowReadRecorder shadowReadRecorder,
      ShadowReadWorkers shadowReadWorkers,
      Clock clock) {
    this.primary = primary;
    this.shadow = shadow;
    this.shadowReadSwitch = shadowReadSwitch;
    this.shadowReadRecorder = shadowReadRecorder;
    this.shadowReadWorkers = shadowReadWorkers;
    this.clock = clock;
  }

  @Override
  public AggregatedQuantities aggregate(
      BillableMetric metric,
      OffsetDateTime start,
      OffsetDateTime end,
      OffsetDateTime receivedBefore,
      Collection<UUID> customerIds) {
    UsageQuestion question = new UsageQuestion(metric, start, end, receivedBefore, customerIds);
    AggregatedQuantities primaryQuantities = question.askTo(primary);
    if (shadowReadSwitch.isOn()) {
      compareBehind(primaryQuantities, question);
    }
    return primaryQuantities;
  }

  private void compareBehind(AggregatedQuantities primaryQuantities, UsageQuestion question) {
    try {
      shadowReadWorkers.submit(() -> compareWithShadow(primaryQuantities, question));
    } catch (RejectedExecutionException withoutRoom) {
      shadowReadRecorder.recordSkipped();
    }
  }

  private void compareWithShadow(AggregatedQuantities primaryQuantities, UsageQuestion question) {
    compareIfStillOn(
        question.metric(),
        () -> {
          List<UsageDifference> differences =
              UsageComparison.differences(primaryQuantities, question.askTo(shadow));
          if (differences.isEmpty()) {
            shadowReadRecorder.recordComparison(question.metric(), differences);
            return;
          }
          recheckLater(question);
        });
  }

  // 두 저장소에 묻는 때가 달라, 그사이 저장된 이벤트만으로도 처음 견주기는 다를 수 있다.
  // 다름을 본 시각 전에 받은 이벤트로 좁혀 두면, 그 이벤트들이 두 저장소에 다 들어간 뒤에는 언제 물어도 답이 같아야 한다.
  private void recheckLater(UsageQuestion question) {
    UsageQuestion settledQuestion = question.receivedBefore(OffsetDateTime.now(clock));
    try {
      shadowReadWorkers.submitDelayed(() -> recheck(settledQuestion));
    } catch (RejectedExecutionException withoutRoom) {
      shadowReadRecorder.recordSkipped();
    }
  }

  private void recheck(UsageQuestion settledQuestion) {
    compareIfStillOn(
        settledQuestion.metric(),
        () -> {
          List<UsageDifference> differences =
              UsageComparison.differences(
                  settledQuestion.askTo(primary), settledQuestion.askTo(shadow));
          if (differences.isEmpty()) {
            shadowReadRecorder.recordSettled();
            return;
          }
          shadowReadRecorder.recordComparison(settledQuestion.metric(), differences);
        });
  }

  // 줄에서 기다리는 사이 읽는 곳을 되돌렸으면 견주지 않는다. 밀린 견주기가 다시 응답을 맡은 저장소를 누르지 않게 한다.
  private void compareIfStillOn(BillableMetric metric, Runnable comparison) {
    try {
      if (!shadowReadSwitch.isOn()) {
        shadowReadRecorder.recordAbandoned();
        return;
      }
      comparison.run();
    } catch (UncomputableUsageException uncomputable) {
      shadowReadRecorder.recordUncomputable(metric, uncomputable);
    } catch (RuntimeException comparisonFailure) {
      // 견주는 저장소는 응답의 근거가 아니다. 조회나 견주기가 실패하면 세어 두고 일꾼은 다음 일을 한다.
      shadowReadRecorder.recordFailure(metric, comparisonFailure);
    }
  }
}
