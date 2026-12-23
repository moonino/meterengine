package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.customer.api.CustomerKey;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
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

  // ClickHouse에는 외래 키가 없어 도입사와 고객을 만들어 둘 필요가 없다.
  @Override
  protected CustomerKey customerOfNewOrganization() {
    return new CustomerKey(UUID.randomUUID(), NO_ENVIRONMENT, UUID.randomUUID());
  }

  // 금액 계산에 쓰는 숫자의 자릿수가 바뀌지 않게 받은 JSON 글자를 그대로 둔다.
  @Test
  void properties는_받은_JSON_글자_그대로_넣는다() {
    String properties = "{\"unit_cost\": 0.2500, \"tokens\": 12345678901234567890}";
    EventIngestMessage message = message(UUID.randomUUID(), "tx-1");

    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(message, properties)));

    assertThat(storedColumn("properties", message)).isEqualTo(properties);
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

  private static String eventTableDefinition() {
    try (InputStream definition =
        ClickHouseEventStoreTest.class.getResourceAsStream(EVENT_TABLE_DEFINITION)) {
      return new String(definition.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }
}
