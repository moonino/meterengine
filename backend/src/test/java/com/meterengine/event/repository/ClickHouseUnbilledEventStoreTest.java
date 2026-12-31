package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.event.api.EventMeters;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.clickhouse.ClickHouseContainer;

class ClickHouseUnbilledEventStoreTest extends UnbilledEventStoreContractTest {

  private static final ClickHouseContainer CLICKHOUSE =
      new ClickHouseContainer("clickhouse/clickhouse-server:26.8");
  private static ClickHouseGateway clickHouseGateway;

  @Autowired private EventMeters eventMeters;

  @BeforeAll
  static void startClickHouse() throws IOException {
    CLICKHOUSE.start();
    clickHouseGateway =
        ClickHouseGateway.connect(
            CLICKHOUSE.getHttpUrl(), CLICKHOUSE.getUsername(), CLICKHOUSE.getPassword());
    try (InputStream definition =
        ClickHouseUnbilledEventStoreTest.class.getResourceAsStream("/clickhouse/event.sql")) {
      clickHouseGateway.execute(new String(definition.readAllBytes(), StandardCharsets.UTF_8));
    }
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
  protected UnbilledEventStore unbilledEventStore() {
    return new ClickHouseUnbilledEventStore(clickHouseGateway, eventMeters);
  }

  // 컨슈머가 넣은 뒤 멈췄다 다시 넣으면 병합 전까지 같은 행이 둘 있다.
  @Test
  void 같은_행이_두_번_들어가_있어도_한_번만_센다() {
    UUID organizationId =
        jdbcTemplate.queryForObject(
            "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
    jdbcTemplate.update(
        "INSERT INTO billable_metric (organization_id, code, name, event_type, aggregation, target_property, dimension_properties) VALUES (?, 'tokens', '토큰', 'chat', 'sum', 'tokens', '{}')",
        organizationId);
    for (String type : new String[] {"chat", "chat", "image", "image"}) {
      insertRow(organizationId, type);
    }
    OffsetDateTime start = OffsetDateTime.parse("2026-12-01T00:00:00+09:00");
    OffsetDateTime end = OffsetDateTime.parse("2027-01-01T00:00:00+09:00");

    UnbilledEventStore store = unbilledEventStore();

    assertThat(store.findUnmatchedTypes(organizationId, start, end).eventCount()).isEqualTo(1);
    assertThat(store.findNonNumericValues(organizationId, start, end).eventCount()).isEqualTo(1);
    assertThat(store.findFutureTimestamps(organizationId, start, end, start).eventCount())
        .isEqualTo(2);
  }

  private static void insertRow(UUID organizationId, String type) {
    clickHouseGateway.execute(
        """
        INSERT INTO event
          (organization_id, environment_scope_id, transaction_id, customer_id, type, properties,
           occurred_at, received_at)
        VALUES ('%s', '00000000-0000-0000-0000-000000000000', 'tx-%s',
          '00000000-0000-0000-0000-000000000001', '%s', '{}',
          '2026-12-10 00:00:00', '2026-12-10 00:00:00')
        """
            .formatted(organizationId, type, type));
  }
}
