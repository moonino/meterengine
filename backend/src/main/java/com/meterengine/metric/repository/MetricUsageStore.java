package com.meterengine.metric.repository;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.entity.BillableMetric;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.UUID;

// 이벤트를 집계해 사용량을 내는 곳이다. 금액의 근거다. 읽는 곳을 옮길 때 구현을 바꿔 끼운다.
public interface MetricUsageStore {

  // 그 달에 발생했고 receivedBefore 전에 받은 이벤트를 집계한다. customerIds가 있으면 그 고객들만 집계한다.
  AggregatedQuantities aggregate(
      BillableMetric metric,
      OffsetDateTime start,
      OffsetDateTime end,
      OffsetDateTime receivedBefore,
      Collection<UUID> customerIds);
}
