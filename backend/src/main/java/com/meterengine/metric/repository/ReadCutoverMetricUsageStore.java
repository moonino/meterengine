package com.meterengine.metric.repository;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.entity.BillableMetric;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.UUID;

// 읽는 곳을 옮기기 전과 뒤의 저장소 가운데 지금 응답할 쪽을 고른다.
// 조회마다 스위치를 다시 물으므로, 단계 값을 바꾸면 배포 없이 읽는 곳이 바뀌고 되돌아간다.
public class ReadCutoverMetricUsageStore implements MetricUsageStore {

  private final MetricUsageStore beforeCutover;
  private final MetricUsageStore afterCutover;
  private final ReadCutoverSwitch readCutoverSwitch;

  public ReadCutoverMetricUsageStore(
      MetricUsageStore beforeCutover,
      MetricUsageStore afterCutover,
      ReadCutoverSwitch readCutoverSwitch) {
    this.beforeCutover = beforeCutover;
    this.afterCutover = afterCutover;
    this.readCutoverSwitch = readCutoverSwitch;
  }

  @Override
  public AggregatedQuantities aggregate(
      BillableMetric metric,
      OffsetDateTime start,
      OffsetDateTime end,
      OffsetDateTime receivedBefore,
      Collection<UUID> customerIds) {
    return answeringStore().aggregate(metric, start, end, receivedBefore, customerIds);
  }

  private MetricUsageStore answeringStore() {
    return readCutoverSwitch.isOn() ? afterCutover : beforeCutover;
  }
}
