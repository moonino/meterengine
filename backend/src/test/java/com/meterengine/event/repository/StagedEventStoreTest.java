package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventTransactionKey;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class StagedEventStoreTest {

  private final EventStore postgresEventStore = mock(EventStore.class);
  private final EventStore clickHouseEventStore = mock(EventStore.class);
  private final EventStoreStageCache eventStoreStageCache = mock(EventStoreStageCache.class);
  private final StagedEventStore stagedEventStore =
      new StagedEventStore(postgresEventStore, clickHouseEventStore, eventStoreStageCache);

  private final EventMessageInsertion insertion = insertion();
  private final EventTransactionKey transactionKey = EventTransactionKey.of(insertion.message());

  @Test
  void 전환_전에는_PostgreSQL에만_넣는다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.BEFORE_TRANSITION);

    stagedEventStore.insertAllMessagesIfAbsent(List.of(insertion));

    verify(postgresEventStore).insertAllMessagesIfAbsent(List.of(insertion));
    verifyNoInteractions(clickHouseEventStore);
  }

  @Test
  void 이중_쓰기에서는_같은_묶음을_ClickHouse에도_넣는다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.DUAL_WRITE);

    stagedEventStore.insertAllMessagesIfAbsent(List.of(insertion));

    verify(postgresEventStore).insertAllMessagesIfAbsent(List.of(insertion));
    verify(clickHouseEventStore).insertAllMessagesIfAbsent(List.of(insertion));
  }

  @Test
  void 이중_쓰기에서도_넣은_키는_PostgreSQL이_돌려준_것이다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.DUAL_WRITE);
    when(postgresEventStore.insertAllMessagesIfAbsent(List.of(insertion)))
        .thenReturn(List.of(transactionKey));
    when(clickHouseEventStore.insertAllMessagesIfAbsent(List.of(insertion))).thenReturn(List.of());

    List<EventTransactionKey> inserted =
        stagedEventStore.insertAllMessagesIfAbsent(List.of(insertion));

    assertThat(inserted).containsExactly(transactionKey);
  }

  @Test
  void PostgreSQL이_받지_않은_묶음은_ClickHouse에_넣지_않는다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.DUAL_WRITE);
    when(postgresEventStore.insertAllMessagesIfAbsent(List.of(insertion)))
        .thenThrow(new DataIntegrityViolationException("제약 위반"));

    assertThatThrownBy(() -> stagedEventStore.insertAllMessagesIfAbsent(List.of(insertion)))
        .isInstanceOf(DataIntegrityViolationException.class);

    verifyNoInteractions(clickHouseEventStore);
  }

  @Test
  void PostgreSQL에_쓰는_동안_이미_있는_이벤트는_PostgreSQL에서만_찾는다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.READ_CUTOVER);
    when(postgresEventStore.findExistingTransactionKeys(List.of(transactionKey)))
        .thenReturn(List.of(transactionKey));

    List<EventTransactionKey> existing =
        stagedEventStore.findExistingTransactionKeys(List.of(transactionKey));

    assertThat(existing).containsExactly(transactionKey);
    verifyNoInteractions(clickHouseEventStore);
  }

  @Test
  void 쓰기를_멈추면_ClickHouse에만_넣고_넣은_키도_ClickHouse가_돌려준_것이다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.CLICKHOUSE_ONLY);
    when(clickHouseEventStore.insertAllMessagesIfAbsent(List.of(insertion)))
        .thenReturn(List.of(transactionKey));

    List<EventTransactionKey> inserted =
        stagedEventStore.insertAllMessagesIfAbsent(List.of(insertion));

    assertThat(inserted).containsExactly(transactionKey);
    verifyNoInteractions(postgresEventStore);
  }

  @Test
  void 쓰기를_멈추면_이미_있는_이벤트를_ClickHouse에서만_찾는다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.CLICKHOUSE_ONLY);
    when(clickHouseEventStore.findExistingTransactionKeys(List.of(transactionKey)))
        .thenReturn(List.of(transactionKey));

    List<EventTransactionKey> existing =
        stagedEventStore.findExistingTransactionKeys(List.of(transactionKey));

    assertThat(existing).containsExactly(transactionKey);
    verifyNoInteractions(postgresEventStore);
  }

  private static EventMessageInsertion insertion() {
    EventIngestMessage message =
        new EventIngestMessage(
            EventIngestMessage.CURRENT_SCHEMA_VERSION,
            UUID.randomUUID(),
            UUID.randomUUID(),
            "tx-1",
            UUID.randomUUID(),
            "api_call",
            Map.of("tokens", 1520),
            OffsetDateTime.now(),
            Instant.now(),
            UUID.randomUUID(),
            "api_key",
            UUID.randomUUID());
    return new EventMessageInsertion(message, "{\"tokens\": 1520}");
  }
}
