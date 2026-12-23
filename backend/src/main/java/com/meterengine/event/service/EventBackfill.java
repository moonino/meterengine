package com.meterengine.event.service;

import com.meterengine.event.dto.EventBackfillProgress;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.event.repository.EventBackfillProgressRepository;
import com.meterengine.event.repository.EventBackfillSourceRepository;
import com.meterengine.event.repository.EventStore;
import com.meterengine.event.repository.EventStoreStageRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

// PostgreSQL에 이미 쌓인 이벤트를 묶음으로 읽어 다른 저장소에 넣는다. 이중 쓰기가 켜진 뒤에 돌린다.
// 묶음을 넣은 뒤에 자리를 적으므로 어느 때 멈춰도 다시 돌리면 적어 둔 자리 다음부터 이어 간다.
public class EventBackfill {

  // 서버가 단계를 다시 읽는 간격(5초)과 그때 넣던 묶음이 끝날 시간을 넉넉히 덮는다.
  // 이보다 일찍 시작하면 옛 단계로 저장된 이벤트가 지나간 자리 뒤에 들어와 빠질 수 있다.
  static final Duration DUAL_WRITE_SETTLING_TIME = Duration.ofSeconds(30);

  private final EventBackfillSourceRepository eventBackfillSourceRepository;
  private final EventStore destination;
  private final EventBackfillProgressRepository eventBackfillProgressRepository;
  private final EventStoreStageRepository eventStoreStageRepository;
  private final EventBackfillPause eventBackfillPause;
  private final Clock clock;
  private final int batchSize;

  public EventBackfill(
      EventBackfillSourceRepository eventBackfillSourceRepository,
      EventStore destination,
      EventBackfillProgressRepository eventBackfillProgressRepository,
      EventStoreStageRepository eventStoreStageRepository,
      EventBackfillPause eventBackfillPause,
      Clock clock,
      int batchSize) {
    this.eventBackfillSourceRepository = eventBackfillSourceRepository;
    this.destination = destination;
    this.eventBackfillProgressRepository = eventBackfillProgressRepository;
    this.eventStoreStageRepository = eventStoreStageRepository;
    this.eventBackfillPause = eventBackfillPause;
    this.clock = clock;
    this.batchSize = batchSize;
  }

  public void run() {
    Instant now = clock.instant();
    requireDualWriteSettled(now);
    eventBackfillProgressRepository.startIfAbsent(now);
    EventBackfillProgress progress = eventBackfillProgressRepository.find();
    if (progress.finished()) {
      return;
    }
    moveAllAfter(progress.lastKey(), progress.receivedEndAt());
    eventBackfillProgressRepository.finish();
  }

  private void requireDualWriteSettled(Instant now) {
    if (!eventStoreStageRepository.find().writesToClickHouse()) {
      throw new IllegalStateException("이중 쓰기가 꺼져 있다. 켠 뒤에 옮겨야 그 뒤에 받는 이벤트가 빠지지 않는다");
    }
    Instant settledAt = eventStoreStageRepository.findChangedAt().plus(DUAL_WRITE_SETTLING_TIME);
    if (now.isBefore(settledAt)) {
      throw new IllegalStateException(
          "단계를 바꾼 뒤 "
              + DUAL_WRITE_SETTLING_TIME.toSeconds()
              + "초가 지나지 않았다. "
              + settledAt
              + " 뒤에 다시 돌린다");
    }
  }

  private void moveAllAfter(Optional<EventTransactionKey> lastKey, Instant receivedEndAt) {
    Optional<EventTransactionKey> movedUpTo = lastKey;
    List<EventMessageInsertion> batch = nextBatch(movedUpTo, receivedEndAt);
    while (!batch.isEmpty()) {
      movedUpTo = Optional.of(move(batch));
      eventBackfillPause.rest();
      batch = nextBatch(movedUpTo, receivedEndAt);
    }
  }

  private List<EventMessageInsertion> nextBatch(
      Optional<EventTransactionKey> lastKey, Instant receivedEndAt) {
    return eventBackfillSourceRepository.findPageAfter(lastKey, receivedEndAt, batchSize);
  }

  // 넣은 뒤에 자리를 적는다. 그 사이에 멈추면 같은 묶음을 다시 읽지만 저장소가 이미 있는 것은 넣지 않는다.
  private EventTransactionKey move(List<EventMessageInsertion> batch) {
    List<EventTransactionKey> inserted = destination.insertAllMessagesIfAbsent(batch);
    EventTransactionKey lastKey = EventTransactionKey.of(batch.getLast().message());
    eventBackfillProgressRepository.advance(lastKey, batch.size(), inserted.size());
    return lastKey;
  }
}
