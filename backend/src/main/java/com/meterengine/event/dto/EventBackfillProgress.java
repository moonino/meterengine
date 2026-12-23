package com.meterengine.event.dto;

import java.time.Instant;
import java.util.Optional;

// 이미 쌓인 이벤트를 옮기는 작업이 어디까지 했는지다. lastKey가 비어 있으면 아직 하나도 옮기지 않았다.
public record EventBackfillProgress(
    Instant receivedEndAt,
    Optional<EventTransactionKey> lastKey,
    long readCount,
    long insertedCount,
    boolean finished) {

  public static EventBackfillProgress notStarted(Instant receivedEndAt) {
    return new EventBackfillProgress(receivedEndAt, Optional.empty(), 0, 0, false);
  }
}
