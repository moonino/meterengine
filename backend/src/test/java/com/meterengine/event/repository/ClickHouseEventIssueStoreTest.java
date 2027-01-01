package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.customer.api.CustomerNames;
import com.meterengine.event.api.EventMeters;
import com.meterengine.event.api.InvoicedCustomers;
import com.meterengine.event.repository.EventIssueStore.IssueQuery;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.clickhouse.ClickHouseContainer;

class ClickHouseEventIssueStoreTest extends EventIssueStoreContractTest {

  private static final ClickHouseContainer CLICKHOUSE =
      new ClickHouseContainer("clickhouse/clickhouse-server:26.8");
  private static ClickHouseGateway clickHouseGateway;

  @Autowired private EventMeters eventMeters;
  @Autowired private CustomerNames customerNames;
  @Autowired private InvoicedCustomers invoicedCustomers;

  @BeforeAll
  static void startClickHouse() throws IOException {
    CLICKHOUSE.start();
    clickHouseGateway =
        ClickHouseGateway.connect(
            CLICKHOUSE.getHttpUrl(), CLICKHOUSE.getUsername(), CLICKHOUSE.getPassword());
    try (InputStream definition =
        ClickHouseEventIssueStoreTest.class.getResourceAsStream("/clickhouse/event.sql")) {
      clickHouseGateway.execute(new String(definition.readAllBytes(), StandardCharsets.UTF_8));
    }
    // 뒤에서 병합되면 같은 행이 둘 있는 때를 시험할 수 없다.
    clickHouseGateway.execute("SYSTEM STOP MERGES event");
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
  protected EventIssueStore eventIssueStore() {
    return new ClickHouseEventIssueStore(
        clickHouseGateway, eventMeters, customerNames, invoicedCustomers, jsonMapper);
  }

  // 컨슈머가 넣은 뒤 멈췄다 다시 넣으면 병합 전까지 같은 행이 둘 있다.
  @Test
  void 같은_행이_두_번_들어가_있어도_한_번만_나온다() {
    UUID organizationId = UUID.randomUUID();
    insertRow(organizationId, "image");
    insertRow(organizationId, "image");

    EventIssueStore.IssuePage found =
        eventIssueStore()
            .search(
                new IssueQuery(
                    organizationId,
                    YearMonth.of(2026, 12),
                    OffsetDateTime.parse("2026-12-01T00:00:00+09:00"),
                    OffsetDateTime.parse("2027-01-01T00:00:00+09:00"),
                    null,
                    null,
                    null,
                    0,
                    20),
                List.of());

    assertThat(found.issues()).hasSize(1);
    assertThat(found.summary().total()).isEqualTo(1);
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
