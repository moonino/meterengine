package com.meterengine.event.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.TestClock;
import com.meterengine.TestEvents;
import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.repository.ClickHouseEventStore;
import com.meterengine.event.repository.EventBackfillProgressRepository;
import com.meterengine.event.repository.EventBackfillSourceRepository;
import com.meterengine.event.repository.EventStoreStageRepository;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.clickhouse.ClickHouseContainer;

// PostgreSQL에 넣은 이벤트가 ClickHouse에 같은 값으로 들어가는지 두 저장소를 실제로 띄워 본다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class EventBackfillToClickHouseTest {

  private static final String EVENT_TABLE_DEFINITION = "/clickhouse/event.sql";
  private static final int BATCH_SIZE = 2;
  private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-24T10:00:00+09:00");
  private static final OffsetDateTime OCCURRED_AT =
      OffsetDateTime.parse("2026-12-01T09:30:15.123456+09:00");
  private static final OffsetDateTime RECEIVED_AT =
      OffsetDateTime.parse("2026-12-01T09:30:16.654321+09:00");

  private static final ClickHouseContainer CLICKHOUSE =
      new ClickHouseContainer("clickhouse/clickhouse-server:26.8");
  private static ClickHouseGateway clickHouseGateway;

  @Autowired private EventBackfillSourceRepository eventBackfillSourceRepository;
  @Autowired private EventBackfillProgressRepository eventBackfillProgressRepository;
  @Autowired private EventStoreStageRepository eventStoreStageRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private final TestClock clock = new TestClock();
  private UUID organizationId;
  private UUID customerId;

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
  void startDualWriteAndCreateCustomer() {
    clock.fix(NOW);
    jdbcTemplate.update(
        "UPDATE event_store_transition SET stage = 1, changed_at = ?", NOW.minusHours(1));
    organizationId =
        jdbcTemplate.queryForObject(
            "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
    customerId =
        jdbcTemplate.queryForObject(
            "INSERT INTO customer (organization_id, name) VALUES (?, '고객') RETURNING id",
            UUID.class,
            organizationId);
  }

  @Test
  void 묶음_크기보다_많은_이벤트도_모두_ClickHouse에_들어간다() {
    store("tx-1", "{}");
    store("tx-2", "{}");
    store("tx-3", "{}");

    eventBackfill().run();

    assertThat(storedColumn("transaction_id")).containsExactly("tx-1", "tx-2", "tx-3");
  }

  @Test
  void 고객과_종류를_그대로_옮긴다() {
    store("tx-1", "{}");

    eventBackfill().run();

    assertThat(storedColumn("concat(toString(customer_id), ' ', type)"))
        .containsExactly(customerId + " llm_request");
  }

  // 금액 계산에 쓰는 숫자다. 소수 자리의 0과 큰 정수가 바뀌면 안 된다. 키 차례와 띄어쓰기는 jsonb가 정한 꼴이다.
  @Test
  void 속성의_숫자는_자릿수까지_그대로_옮긴다() {
    store("tx-1", "{\"unit_cost\": 0.2500, \"tokens\": 12345678901234567890}");

    eventBackfill().run();

    assertThat(storedColumn("properties"))
        .containsExactly("{\"tokens\": 12345678901234567890, \"unit_cost\": 0.2500}");
  }

  @Test
  void 일어난_시각과_받은_시각을_마이크로초까지_옮긴다() {
    store("tx-1", "{}");

    eventBackfill().run();

    assertThat(storedColumn("concat(toString(occurred_at), ' ', toString(received_at))"))
        .containsExactly("2026-12-01 00:30:15.123456 2026-12-01 00:30:16.654321");
  }

  // 진행을 적은 줄을 잃고 처음부터 다시 돌려도 같은 이벤트가 두 번 들어가지 않는다.
  @Test
  void 처음부터_다시_옮겨도_행이_늘지_않는다() {
    store("tx-1", "{}");
    store("tx-2", "{}");
    eventBackfill().run();
    jdbcTemplate.update("DELETE FROM event_backfill");

    eventBackfill().run();

    assertThat(storedColumn("transaction_id")).containsExactly("tx-1", "tx-2");
  }

  private EventBackfill eventBackfill() {
    return new EventBackfill(
        eventBackfillSourceRepository,
        new ClickHouseEventStore(clickHouseGateway),
        eventBackfillProgressRepository,
        eventStoreStageRepository,
        () -> {},
        clock,
        BATCH_SIZE);
  }

  private void store(String transactionId, String propertiesJson) {
    TestEvents.insert(
        jdbcTemplate,
        organizationId,
        transactionId,
        customerId,
        "llm_request",
        propertiesJson,
        OCCURRED_AT,
        RECEIVED_AT);
  }

  // 병합 전이라 같은 행이 둘이면 둘 다 보인다. FINAL을 쓰지 않아 겹쳐 들어간 것을 놓치지 않는다.
  private List<String> storedColumn(String columnExpression) {
    return clickHouseGateway.query(
        "SELECT "
            + columnExpression
            + " AS value FROM event"
            + " WHERE organization_id = {organization_id:UUID} ORDER BY transaction_id",
        Map.of("organization_id", organizationId),
        record -> record.string("value"));
  }

  private static String eventTableDefinition() {
    try (InputStream definition =
        EventBackfillToClickHouseTest.class.getResourceAsStream(EVENT_TABLE_DEFINITION)) {
      return new String(definition.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }
}
