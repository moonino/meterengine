package com.meterengine.metric.repository;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.entity.BillableMetric;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.UUID;

// 사용량 저장소에 묻는 집계 하나다. 같은 것을 두 저장소에 묻기 위해 묶어 둔다.
record UsageQuestion(
    BillableMetric metric,
    OffsetDateTime startAt,
    OffsetDateTime endAt,
    OffsetDateTime receivedEndAt,
    Collection<UUID> customerIds) {

  AggregatedQuantities askTo(MetricUsageStore store) {
    return store.aggregate(metric, startAt, endAt, receivedEndAt, customerIds);
  }
}
