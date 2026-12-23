package com.meterengine.event.repository;

import com.meterengine.TestcontainersConfiguration;
import com.meterengine.customer.api.CustomerKey;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PostgresEventStoreTest extends EventStoreContractTest {

  // 환경을 나누기 전의 고객과 이벤트는 환경 없이 저장된다.
  private static final UUID NO_ENVIRONMENT = null;

  @Autowired private EventRepository eventRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Override
  protected EventStore eventStore() {
    return eventRepository;
  }

  @Override
  protected ReceivedEventCounts receivedEventCounts() {
    return eventRepository;
  }

  @Override
  protected CustomerKey customerOfNewOrganization() {
    UUID organizationId =
        jdbcTemplate.queryForObject(
            "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
    UUID customerId =
        jdbcTemplate.queryForObject(
            "INSERT INTO customer (organization_id, name) VALUES (?, '고객') RETURNING id",
            UUID.class,
            organizationId);
    return new CustomerKey(organizationId, NO_ENVIRONMENT, customerId);
  }
}
