package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.customer.api.CustomerKey;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventScope;
import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.global.security.BusinessEnvironmentContext;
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
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.clickhouse.ClickHouseContainer;

class ClickHouseEventStoreTest extends EventStoreContractTest {

  private static final String EVENT_TABLE_DEFINITION = "/clickhouse/event.sql";
  // 환경을 나누기 전의 이벤트는 환경 없이 저장된다.
  private static final UUID NO_ENVIRONMENT = null;
  private static final OffsetDateTime OCCURRED_AT =
      OffsetDateTime.parse("2026-12-01T09:30:15.123456+09:00");
  private static final Instant ACCEPTED_AT = Instant.parse("2026-12-01T00:30:16.654321Z");

  private static final String SORTING_KEY_OF_EVENT_TABLE =
      "SELECT sorting_key AS value FROM system.tables"
          + " WHERE database = currentDatabase() AND name = 'event'";
  private static final String INDEX_TYPE_ON_TRANSACTION_ID =
      "SELECT type AS value FROM system.data_skipping_indices"
          + " WHERE database = currentDatabase() AND table = 'event' AND expr = 'transaction_id'";

  private static final int MANY_KEYS = 5000;
  private static final int KEYS_OF_LONGEST_IDS = 600;
  private static final int LONGEST_TRANSACTION_ID_LENGTH = 255;

  private static final ClickHouseContainer CLICKHOUSE =
      new ClickHouseContainer("clickhouse/clickhouse-server:26.8");
  private static ClickHouseGateway clickHouseGateway;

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

  @Override
  protected EventStore eventStore() {
    return new ClickHouseEventStore(clickHouseGateway);
  }

  @Override
  protected ReceivedEventCounts receivedEventCounts() {
    return new ClickHouseEventStore(clickHouseGateway);
  }

  // ClickHouse에는 외래 키가 없어 도입사와 고객을 만들어 둘 필요가 없다.
  @Override
  protected CustomerKey customerOfNewOrganization() {
    return new CustomerKey(UUID.randomUUID(), NO_ENVIRONMENT, UUID.randomUUID());
  }

  // 컨슈머가 찾기와 넣기 사이에 멈췄다 다시 넣으면 병합 전까지 같은 행이 둘 있다.
  @Test
  void 같은_이벤트가_두_번_들어가_있어도_한_번만_센다() {
    UUID organizationId = UUID.randomUUID();
    Map<String, Object> row =
        Map.of(
            "organization_id", organizationId,
            "environment_scope_id", BusinessEnvironmentContext.scopeId(NO_ENVIRONMENT),
            "transaction_id", "tx-1",
            "customer_id", UUID.randomUUID(),
            "type", "api_call",
            "properties", "{}",
            "occurred_at", "2026-12-01 00:30:15.123456",
            "received_at", "2026-12-01 00:30:16.654321");
    clickHouseGateway.insert("event", List.of(row));
    clickHouseGateway.insert("event", List.of(row));

    Map<EventScope, Long> counts =
        receivedEventCounts().countByScope(ACCEPTED_AT, ACCEPTED_AT.plusSeconds(1));

    assertThat(counts)
        .containsEntry(
            new EventScope(organizationId, BusinessEnvironmentContext.scopeId(NO_ENVIRONMENT)), 1L);
  }

  // 사용량 조회는 종류, 고객, 기간으로 거른다. 그 순서로 정렬돼 있어야 읽을 행을 건너뛴다.
  @Test
  void 표는_사용량_조회가_거르는_열의_순서로_정렬한다() {
    assertThat(singleValueOf(SORTING_KEY_OF_EVENT_TABLE))
        .isEqualTo(
            "organization_id, environment_scope_id, type, customer_id, occurred_at, transaction_id");
  }

  // 번호가 정렬 키의 끝이라 넣기 전에 번호로 찾는 조회는 이 인덱스로 건너뛴다.
  @Test
  void transaction_id에_블룸_필터_인덱스를_둔다() {
    assertThat(singleValueOf(INDEX_TYPE_ON_TRANSACTION_ID)).isEqualTo("bloom_filter");
  }

  // 금액 계산에 쓰는 숫자의 자릿수가 바뀌지 않게 받은 JSON 글자를 그대로 둔다.
  @Test
  void properties는_받은_JSON_글자_그대로_넣는다() {
    String properties = "{\"unit_cost\": 0.2500, \"tokens\": 12345678901234567890}";
    EventIngestMessage message = message(UUID.randomUUID(), "tx-1");

    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(message, properties)));

    assertThat(storedColumn("properties", message)).isEqualTo(properties);
  }

  // ClickHouse의 JSON 함수는 숫자를 실수로 거쳐 자릿수가 바뀐다. 집계가 읽을 값은 넣을 때 꺼내 둔다.
  @Test
  void 최상위_속성의_값을_글자로_꺼내_함께_넣는다() {
    EventIngestMessage message = message(UUID.randomUUID(), "tx-1");

    eventStore()
        .insertAllMessagesIfAbsent(
            List.of(new EventMessageInsertion(message, "{\"tokens\": 1.50, \"model\": \"opus\"}")));

    assertThat(storedColumn("property_texts['tokens']", message)).isEqualTo("1.50");
    assertThat(storedColumn("property_texts['model']", message)).isEqualTo("\"opus\"");
  }

  @Test
  void 십진수에_담기는_숫자와_담기지_않는_숫자의_이름을_나눠_넣는다() {
    EventIngestMessage message = message(UUID.randomUUID(), "tx-1");

    eventStore()
        .insertAllMessagesIfAbsent(
            List.of(new EventMessageInsertion(message, "{\"tokens\": 10, \"huge\": 1e40}")));

    assertThat(storedColumn("toString(decimal_properties)", message)).isEqualTo("['tokens']");
    assertThat(storedColumn("toString(oversized_number_properties)", message))
        .isEqualTo("['huge']");
  }

  @Test
  void occurred_at은_마이크로초까지_UTC로_넣는다() {
    EventIngestMessage message = message(UUID.randomUUID(), "tx-1");

    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(message, "{}")));

    assertThat(storedColumn("toString(occurred_at)", message))
        .isEqualTo("2026-12-01 00:30:15.123456");
  }

  // 저장이 늦어도 받은 시각이 밀리지 않게 수집 서버가 받은 시각을 넣는다.
  @Test
  void received_at은_수집_서버가_받은_시각이다() {
    EventIngestMessage message = message(UUID.randomUUID(), "tx-1");

    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(message, "{}")));

    assertThat(storedColumn("toString(received_at)", message))
        .isEqualTo("2026-12-01 00:30:16.654321");
  }

  // transaction_id는 도입사가 정하는 글자다. 따옴표가 SQL로 읽히면 안 된다.
  @Test
  void 따옴표와_역슬래시가_든_transaction_id도_넣고_찾는다() {
    EventIngestMessage message = message(UUID.randomUUID(), "tx-'1\\' OR 1=1 --");
    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(message, "{}")));

    List<EventTransactionKey> existing =
        eventStore().findExistingTransactionKeys(List.of(EventTransactionKey.of(message)));

    assertThat(existing).containsExactly(EventTransactionKey.of(message));
  }

  // ClickHouse는 HTTP 매개변수 하나를 128KiB까지만 받는다. 키 5,000개의 UUID 배열은 그보다 크다.
  @Test
  void 한_번에_찾는_키가_많아도_있는_것을_찾는다() {
    UUID organizationId = UUID.randomUUID();
    EventIngestMessage stored = message(organizationId, "tx-stored");
    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(stored, "{}")));
    List<EventTransactionKey> keys =
        Stream.concat(
                IntStream.range(0, MANY_KEYS)
                    .mapToObj(index -> keyOf(organizationId, "tx-" + index)),
                Stream.of(EventTransactionKey.of(stored)))
            .toList();

    List<EventTransactionKey> existing = eventStore().findExistingTransactionKeys(keys);

    assertThat(existing).containsExactly(EventTransactionKey.of(stored));
  }

  // 컨슈머가 한 번에 받는 묶음(500건)보다 조금 많은 수다. transaction_id가 허용된 가장 긴 길이면 글자만으로 128KiB를 넘는다.
  @Test
  void transaction_id가_가장_길어도_한_묶음에서_있는_것을_찾는다() {
    UUID organizationId = UUID.randomUUID();
    EventIngestMessage stored = message(organizationId, longestTransactionId(0));
    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(stored, "{}")));
    List<EventTransactionKey> keys =
        IntStream.range(0, KEYS_OF_LONGEST_IDS)
            .mapToObj(index -> keyOf(organizationId, longestTransactionId(index)))
            .toList();

    List<EventTransactionKey> existing = eventStore().findExistingTransactionKeys(keys);

    assertThat(existing).containsExactly(EventTransactionKey.of(stored));
  }

  // 따옴표는 매개변수로 보낼 때 앞에 역슬래시가 붙어 두 배가 된다.
  @Test
  void 따옴표로_된_가장_긴_transaction_id도_한_묶음에서_찾는다() {
    UUID organizationId = UUID.randomUUID();
    EventIngestMessage stored = message(organizationId, longestTransactionIdOfQuotes(0));
    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(stored, "{}")));
    List<EventTransactionKey> keys =
        IntStream.range(0, KEYS_OF_LONGEST_IDS)
            .mapToObj(index -> keyOf(organizationId, longestTransactionIdOfQuotes(index)))
            .toList();

    List<EventTransactionKey> existing = eventStore().findExistingTransactionKeys(keys);

    assertThat(existing).containsExactly(EventTransactionKey.of(stored));
  }

  private static EventTransactionKey keyOf(UUID organizationId, String transactionId) {
    return new EventTransactionKey(
        organizationId, BusinessEnvironmentContext.scopeId(NO_ENVIRONMENT), transactionId);
  }

  // 한글은 UTF-8로 세 바이트다. 번호를 앞에 붙여 서로 다르게 한다.
  private static String longestTransactionId(int index) {
    String prefix = index + "-";
    return prefix + "가".repeat(LONGEST_TRANSACTION_ID_LENGTH - prefix.length());
  }

  private static String longestTransactionIdOfQuotes(int index) {
    String prefix = index + "-";
    return prefix + "'".repeat(LONGEST_TRANSACTION_ID_LENGTH - prefix.length());
  }

  private static EventIngestMessage message(UUID organizationId, String transactionId) {
    return new EventIngestMessage(
        EventIngestMessage.CURRENT_SCHEMA_VERSION,
        organizationId,
        NO_ENVIRONMENT,
        transactionId,
        UUID.randomUUID(),
        "api_call",
        Map.of(),
        OCCURRED_AT,
        ACCEPTED_AT,
        UUID.randomUUID(),
        "api_key",
        UUID.randomUUID());
  }

  private static String storedColumn(String columnExpression, EventIngestMessage message) {
    List<String> values =
        clickHouseGateway.query(
            "SELECT "
                + columnExpression
                + " AS value FROM event"
                + " WHERE organization_id = {organization_id:UUID}"
                + " AND environment_scope_id = {environment_scope_id:UUID}"
                + " AND transaction_id = {transaction_id:String}",
            Map.of(
                "organization_id", message.organizationId(),
                "environment_scope_id", BusinessEnvironmentContext.scopeId(message.environmentId()),
                "transaction_id", message.transactionId()),
            record -> record.string("value"));
    assertThat(values).hasSize(1);
    return values.getFirst();
  }

  private static String singleValueOf(String query) {
    List<String> values =
        clickHouseGateway.query(query, Map.of(), record -> record.string("value"));
    assertThat(values).hasSize(1);
    return values.getFirst();
  }

  private static String eventTableDefinition() {
    try (InputStream definition =
        ClickHouseEventStoreTest.class.getResourceAsStream(EVENT_TABLE_DEFINITION)) {
      return new String(definition.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }
}
