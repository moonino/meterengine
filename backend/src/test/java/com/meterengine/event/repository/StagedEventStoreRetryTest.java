package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.clickhouse.ClickHouseContainer;

// 컨슈머는 저장이 던지면 PostgreSQL의 트랜잭션을 되돌리고 같은 묶음을 다시 읽는다. 그 뒤에 두 저장소가 같은지 본다.
// event는 지울 수 없는 표라 시험 전체를 되돌린다. 컨슈머의 트랜잭션은 그 안의 세이브포인트로 흉내 낸다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class StagedEventStoreRetryTest {

  private static final String EVENT_TABLE_DEFINITION = "/clickhouse/event.sql";
  private static final int BATCH_SIZE = 3;
  private static final UUID NO_ENVIRONMENT = null;
  private static final String BEGIN_CONSUMER_TRANSACTION = "SAVEPOINT consumer_transaction";
  private static final String ROLLBACK_CONSUMER_TRANSACTION =
      "ROLLBACK TO SAVEPOINT consumer_transaction";

  private static final ClickHouseContainer CLICKHOUSE =
      new ClickHouseContainer("clickhouse/clickhouse-server:26.8");
  private static ClickHouseGateway clickHouseGateway;

  @Autowired private EventRepository eventRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private final EventStoreStageCache eventStoreStageCache = mock(EventStoreStageCache.class);
  private UUID organizationId;
  private List<EventMessageInsertion> batch;

  @BeforeAll
  static void startClickHouse() {
    CLICKHOUSE.start();
    clickHouseGateway =
        ClickHouseGateway.connect(
            CLICKHOUSE.getHttpUrl(), CLICKHOUSE.getUsername(), CLICKHOUSE.getPassword());
    clickHouseGateway.execute(eventTableDefinition());
  }

  @AfterAll
  static void stopClickHouse() {
    clickHouseGateway.close();
    CLICKHOUSE.stop();
  }

  @BeforeEach
  void prepareBatchInDualWrite() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.DUAL_WRITE);
    organizationId =
        jdbcTemplate.queryForObject(
            "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
    UUID customerId =
        jdbcTemplate.queryForObject(
            "INSERT INTO customer (organization_id, name) VALUES (?, '고객') RETURNING id",
            UUID.class,
            organizationId);
    batch =
        IntStream.range(0, BATCH_SIZE)
            .mapToObj(index -> insertion(customerId, "tx-" + index))
            .toList();
  }

  @Test
  void ClickHouse가_실패하면_PostgreSQL에_넣은_것도_되돌려진다() {
    StagedEventStore stagedEventStore = stagedEventStore(new FailingOnceEventStore(clickHouse()));

    assertThatThrownBy(() -> storeInConsumerTransaction(stagedEventStore))
        .isInstanceOf(DataAccessResourceFailureException.class);

    assertThat(postgresCount()).isZero();
  }

  @Test
  void ClickHouse가_실패한_묶음을_다시_넣으면_두_저장소의_건수가_같다() {
    StagedEventStore stagedEventStore = stagedEventStore(new FailingOnceEventStore(clickHouse()));
    assertThatThrownBy(() -> storeInConsumerTransaction(stagedEventStore))
        .isInstanceOf(DataAccessResourceFailureException.class);

    storeInConsumerTransaction(stagedEventStore);

    assertThat(postgresCount()).isEqualTo(BATCH_SIZE);
    assertThat(clickHouseCount()).isEqualTo(BATCH_SIZE);
  }

  // 두 저장소에 다 넣은 뒤 PostgreSQL의 커밋만 실패한 경우다. ClickHouse에는 되돌리기가 없다.
  @Test
  void PostgreSQL만_되돌려진_묶음을_다시_넣어도_ClickHouse에는_한_번만_들어간다() {
    StagedEventStore stagedEventStore = stagedEventStore(clickHouse());
    jdbcTemplate.execute(BEGIN_CONSUMER_TRANSACTION);
    stagedEventStore.insertAllMessagesIfAbsent(batch);
    jdbcTemplate.execute(ROLLBACK_CONSUMER_TRANSACTION);

    storeInConsumerTransaction(stagedEventStore);

    assertThat(postgresCount()).isEqualTo(BATCH_SIZE);
    assertThat(clickHouseCount()).isEqualTo(BATCH_SIZE);
  }

  @Test
  void 쓰기를_멈추면_다시_온_묶음도_ClickHouse가_걸러_한_번만_들어간다() {
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.CLICKHOUSE_ONLY);
    StagedEventStore stagedEventStore = stagedEventStore(clickHouse());

    List<EventTransactionKey> first = stagedEventStore.insertAllMessagesIfAbsent(batch);
    List<EventTransactionKey> again = stagedEventStore.insertAllMessagesIfAbsent(batch);

    assertThat(first).hasSize(BATCH_SIZE);
    assertThat(again).isEmpty();
    assertThat(postgresCount()).isZero();
    assertThat(clickHouseCount()).isEqualTo(BATCH_SIZE);
  }

  // 이중 쓰기 동안 두 저장소에 들어간 이벤트가 쓰기를 멈춘 뒤에 다시 온 경우다.
  @Test
  void 쓰기를_멈추기_전에_받은_이벤트가_다시_와도_넣지_않는다() {
    StagedEventStore stagedEventStore = stagedEventStore(clickHouse());
    storeInConsumerTransaction(stagedEventStore);
    when(eventStoreStageCache.current()).thenReturn(EventStoreStage.CLICKHOUSE_ONLY);

    List<EventTransactionKey> again = stagedEventStore.insertAllMessagesIfAbsent(batch);

    assertThat(again).isEmpty();
    assertThat(clickHouseCount()).isEqualTo(BATCH_SIZE);
  }

  private StagedEventStore stagedEventStore(EventStore clickHouseEventStore) {
    return new StagedEventStore(eventRepository, clickHouseEventStore, eventStoreStageCache);
  }

  private static EventStore clickHouse() {
    return new ClickHouseEventStore(clickHouseGateway);
  }

  private void storeInConsumerTransaction(StagedEventStore stagedEventStore) {
    jdbcTemplate.execute(BEGIN_CONSUMER_TRANSACTION);
    try {
      stagedEventStore.insertAllMessagesIfAbsent(batch);
    } catch (RuntimeException storeFailure) {
      jdbcTemplate.execute(ROLLBACK_CONSUMER_TRANSACTION);
      throw storeFailure;
    }
  }

  private int postgresCount() {
    return jdbcTemplate.queryForObject(
        "SELECT count(*) FROM event WHERE organization_id = ?", Integer.class, organizationId);
  }

  // 병합 전의 행을 그대로 센다. 같은 이벤트가 두 번 들어갔으면 묶음 크기보다 크게 나온다.
  private int clickHouseCount() {
    return clickHouseGateway
        .query(
            "SELECT toString(count()) AS row_count FROM event"
                + " WHERE organization_id = {organization_id:UUID}",
            Map.of("organization_id", organizationId),
            record -> Integer.parseInt(record.string("row_count")))
        .getFirst();
  }

  private EventMessageInsertion insertion(UUID customerId, String transactionId) {
    EventIngestMessage message =
        new EventIngestMessage(
            EventIngestMessage.CURRENT_SCHEMA_VERSION,
            organizationId,
            NO_ENVIRONMENT,
            transactionId,
            customerId,
            "api_call",
            Map.of("tokens", 1520),
            OffsetDateTime.now(),
            Instant.now(),
            UUID.randomUUID(),
            "api_key",
            UUID.randomUUID());
    return new EventMessageInsertion(message, "{\"tokens\": 1520}");
  }

  private static String eventTableDefinition() {
    try (InputStream definition =
        StagedEventStoreRetryTest.class.getResourceAsStream(EVENT_TABLE_DEFINITION)) {
      return new String(definition.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }

  // 처음 한 번은 ClickHouse에 닿지 못한 것처럼 던지고 그 뒤로는 진짜 저장소에 넘긴다.
  private static final class FailingOnceEventStore implements EventStore {

    private final EventStore eventStore;
    private boolean failed;

    private FailingOnceEventStore(EventStore eventStore) {
      this.eventStore = eventStore;
    }

    @Override
    public List<EventTransactionKey> findExistingTransactionKeys(
        List<EventTransactionKey> transactionKeys) {
      return eventStore.findExistingTransactionKeys(transactionKeys);
    }

    @Override
    public List<EventTransactionKey> insertAllMessagesIfAbsent(
        List<EventMessageInsertion> insertions) {
      if (!failed) {
        failed = true;
        throw new DataAccessResourceFailureException("ClickHouse에 닿지 못함");
      }
      return eventStore.insertAllMessagesIfAbsent(insertions);
    }
  }
}
