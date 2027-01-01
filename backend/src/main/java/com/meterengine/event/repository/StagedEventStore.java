package com.meterengine.event.repository;

import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventTransactionKey;
import java.util.List;

// 전환 단계에 따라 쓰는 곳을 정한다. 이중 쓰기 단계에서는 같은 묶음을 두 저장소에 넣는다.
// 넣은 것과 이미 있던 것의 판정은 PostgreSQL에 쓰는 동안 PostgreSQL을, 쓰기를 멈춘 뒤에는 ClickHouse를 따른다.
public class StagedEventStore implements EventStore {

  private final EventStore postgresEventStore;
  private final EventStore clickHouseEventStore;
  private final EventStoreStageCache eventStoreStageCache;

  public StagedEventStore(
      EventStore postgresEventStore,
      EventStore clickHouseEventStore,
      EventStoreStageCache eventStoreStageCache) {
    this.postgresEventStore = postgresEventStore;
    this.clickHouseEventStore = clickHouseEventStore;
    this.eventStoreStageCache = eventStoreStageCache;
  }

  @Override
  public List<EventTransactionKey> findExistingTransactionKeys(
      List<EventTransactionKey> transactionKeys) {
    EventStore decidingStore =
        eventStoreStageCache.current().writesToPostgres()
            ? postgresEventStore
            : clickHouseEventStore;
    return decidingStore.findExistingTransactionKeys(transactionKeys);
  }

  // PostgreSQL에 먼저 넣는다. 제약에 걸린 묶음이 되돌릴 수 없는 ClickHouse에 먼저 들어가지 않게 한다.
  // ClickHouse가 던지면 호출한 쪽의 트랜잭션이 되돌려지고, 다시 넣을 때 두 저장소 모두 없는 것만 넣는다.
  @Override
  public List<EventTransactionKey> insertAllMessagesIfAbsent(
      List<EventMessageInsertion> insertions) {
    // 묶음 중간에 단계가 바뀌어도 한 묶음은 한 단계로 넣는다.
    EventStoreStage stage = eventStoreStageCache.current();
    if (!stage.writesToPostgres()) {
      return clickHouseEventStore.insertAllMessagesIfAbsent(insertions);
    }
    List<EventTransactionKey> inserted = postgresEventStore.insertAllMessagesIfAbsent(insertions);
    if (stage.writesToClickHouse()) {
      clickHouseEventStore.insertAllMessagesIfAbsent(insertions);
    }
    return inserted;
  }
}
