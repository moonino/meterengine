package com.meterengine.event.repository;

import com.meterengine.event.dto.UnbilledEventsResponse.FutureTimestamp;
import com.meterengine.event.dto.UnbilledEventsResponse.MetricCounts;
import com.meterengine.event.dto.UnbilledEventsResponse.UnmatchedType;
import java.time.OffsetDateTime;
import java.util.UUID;

// 청구에 들어가지 못하는 이벤트를 센다. 기간은 한국 시각으로 한 달 안이고, 환경은 지금 요청의 환경이다.
public interface UnbilledEventStore {

  UnmatchedType findUnmatchedTypes(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt);

  MetricCounts findNonNumericValues(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt);

  MetricCounts findNegativeQuantities(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt);

  FutureTimestamp findFutureTimestamps(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime endAt, OffsetDateTime cutoffAt);
}
