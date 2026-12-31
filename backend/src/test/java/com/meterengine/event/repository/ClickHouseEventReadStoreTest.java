package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.customer.api.CustomerNames;
import com.meterengine.event.service.EventSearch;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.clickhouse.ClickHouseContainer;

class ClickHouseEventReadStoreTest extends EventReadStoreContractTest {

  private static final ClickHouseContainer CLICKHOUSE =
      new ClickHouseContainer("clickhouse/clickhouse-server:26.8");
  private static ClickHouseGateway clickHouseGateway;

  @Autowired private CustomerNames customerNames;

  @BeforeAll
  static void startClickHouse() throws IOException {
    CLICKHOUSE.start();
    clickHouseGateway =
        ClickHouseGateway.connect(
            CLICKHOUSE.getHttpUrl(), CLICKHOUSE.getUsername(), CLICKHOUSE.getPassword());
    try (InputStream definition =
        ClickHouseEventReadStoreTest.class.getResourceAsStream("/clickhouse/event.sql")) {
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
  protected EventReadStore eventReadStore() {
    return new ClickHouseEventReadStore(clickHouseGateway, customerNames);
  }

  // 컨슈머가 넣은 뒤 멈췄다 다시 넣으면 병합 전까지 같은 행이 둘 있다.
  @Test
  void 같은_행이_두_번_들어가_있어도_한_번만_나온다() {
    UUID organizationId = UUID.randomUUID();
    insertSameRow(organizationId);
    insertSameRow(organizationId);
    EventSearch search =
        EventSearch.resolve(YearMonth.of(2026, 12), null, null, null, null, null, null);

    assertThat(eventReadStore().findPage(organizationId, null, null, search, 0, 20)).hasSize(1);
    assertThat(eventReadStore().count(organizationId, null, null, search)).isEqualTo(1);
  }

  private static void insertSameRow(UUID organizationId) {
    clickHouseGateway.execute(
        """
        INSERT INTO event
          (organization_id, environment_scope_id, transaction_id, customer_id, type, properties,
           occurred_at, received_at)
        VALUES ('%s', '00000000-0000-0000-0000-000000000000', 'tx-1',
          '00000000-0000-0000-0000-000000000001', 'chat', '{}',
          '2026-12-10 00:00:00', '2026-12-10 00:00:00')
        """
            .formatted(organizationId));
  }
}
