package com.meterengine.event.repository;

import com.meterengine.event.dto.UnbilledEventsResponse.FutureTimestamp;
import com.meterengine.event.dto.UnbilledEventsResponse.MetricCounts;
import com.meterengine.event.dto.UnbilledEventsResponse.UnmatchedType;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.function.BooleanSupplier;

// 조회마다 전환했는지 다시 물으므로, 단계 값을 바꾸면 배포 없이 읽는 곳이 바뀌고 되돌아간다.
public class ReadCutoverUnbilledEventStore implements UnbilledEventStore {

  private final UnbilledEventStore beforeCutover;
  private final UnbilledEventStore afterCutover;
  private final BooleanSupplier isCutOver;

  public ReadCutoverUnbilledEventStore(
      UnbilledEventStore beforeCutover,
      UnbilledEventStore afterCutover,
      BooleanSupplier isCutOver) {
    this.beforeCutover = beforeCutover;
    this.afterCutover = afterCutover;
    this.isCutOver = isCutOver;
  }

  @Override
  public UnmatchedType findUnmatchedTypes(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    return answeringStore().findUnmatchedTypes(organizationId, startAt, cutoffAt);
  }

  @Override
  public MetricCounts findNonNumericValues(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    return answeringStore().findNonNumericValues(organizationId, startAt, cutoffAt);
  }

  @Override
  public MetricCounts findNegativeQuantities(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    return answeringStore().findNegativeQuantities(organizationId, startAt, cutoffAt);
  }

  @Override
  public FutureTimestamp findFutureTimestamps(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime endAt, OffsetDateTime cutoffAt) {
    return answeringStore().findFutureTimestamps(organizationId, startAt, endAt, cutoffAt);
  }

  private UnbilledEventStore answeringStore() {
    return isCutOver.getAsBoolean() ? afterCutover : beforeCutover;
  }
}
