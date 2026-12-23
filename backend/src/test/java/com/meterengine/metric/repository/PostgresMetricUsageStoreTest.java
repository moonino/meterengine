package com.meterengine.metric.repository;

import com.meterengine.TestcontainersConfiguration;
import com.meterengine.customer.api.CustomerKey;
import com.meterengine.event.repository.EventRepository;
import com.meterengine.event.repository.EventStore;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PostgresMetricUsageStoreTest extends MetricUsageStoreContractTest {

  // 환경을 나누기 전의 고객과 이벤트는 환경 없이 저장된다.
  private static final UUID NO_ENVIRONMENT = null;

  @Autowired private BillableMetricUsageRepository billableMetricUsageRepository;
  @Autowired private EventRepository eventRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Override
  protected MetricUsageStore metricUsageStore() {
    return billableMetricUsageRepository;
  }

  @Override
  protected EventStore eventStore() {
    return eventRepository;
  }

  @Override
  protected CustomerKey customerOfNewOrganization() {
    UUID organizationId =
        jdbcTemplate.queryForObject(
            "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
    return customerOf(organizationId);
  }

  @Override
  protected CustomerKey anotherCustomerOfSameOrganization(CustomerKey customer) {
    return customerOf(customer.organizationId());
  }

  private CustomerKey customerOf(UUID organizationId) {
    UUID customerId =
        jdbcTemplate.queryForObject(
            "INSERT INTO customer (organization_id, name) VALUES (?, ?) RETURNING id",
            UUID.class,
            organizationId,
            "고객 " + UUID.randomUUID());
    return new CustomerKey(organizationId, NO_ENVIRONMENT, customerId);
  }
}
