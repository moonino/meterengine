package com.meterengine.metric.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.meterengine.customer.api.CustomerKey;
import com.meterengine.event.repository.ClickHouseEventStore;
import com.meterengine.event.repository.EventStore;
import com.meterengine.global.clickhouse.ClickHouseDateTime64;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.clickhouse.ClickHouseContainer;
import tools.jackson.databind.json.JsonMapper;

class ClickHouseMetricUsageStoreTest extends MetricUsageStoreContractTest {

  private static final String EVENT_TABLE_DEFINITION = "/clickhouse/event.sql";
  // 환경을 나누기 전의 이벤트는 환경 없이 저장된다.
  private static final UUID NO_ENVIRONMENT = null;
  // 정수부가 41자리다. ClickHouse에서 계산하는 범위(37자리)를 넘는다.
  private static final String BEYOND_DECIMAL_RANGE = "1e40";
  // 정수부가 51자리다. 계산하는 범위뿐 아니라 ClickHouse의 십진수 형(정수부 46자리)에도 담기지 않는다.
  private static final String BEYOND_DECIMAL_TYPE = "1e50";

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
  protected MetricUsageStore metricUsageStore() {
    return new ClickHouseMetricUsageStore(clickHouseGateway, JsonMapper.builder().build());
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

  @Override
  protected CustomerKey anotherCustomerOfSameOrganization(CustomerKey customer) {
    return new CustomerKey(customer.organizationId(), NO_ENVIRONMENT, UUID.randomUUID());
  }

  // 컨슈머가 찾기와 넣기 사이에 멈췄다 다시 넣으면 병합 전까지 같은 행이 둘 있다.
  @Test
  void 같은_이벤트가_두_번_들어가_있어도_한_번만_집계한다() {
    CustomerKey customer = customerOfNewOrganization();
    Map<String, Object> row =
        Map.of(
            "organization_id", customer.organizationId(),
            "environment_scope_id", BusinessEnvironmentContext.scopeId(NO_ENVIRONMENT),
            "transaction_id", "tx-1",
            "customer_id", customer.customerId(),
            "type", EVENT_TYPE,
            "properties", "{\"tokens\": 10}",
            "property_texts", Map.of(TARGET_PROPERTY, "10"),
            "decimal_properties", List.of(TARGET_PROPERTY),
            "occurred_at", ClickHouseDateTime64.textOf(IN_MONTH.toInstant()),
            "received_at", ClickHouseDateTime64.textOf(ACCEPTED_BEFORE_CUTOFF));
    clickHouseGateway.insert("event", List.of(row));
    clickHouseGateway.insert("event", List.of(row));

    assertThat(totalOf(customer, "sum").rawQuantity()).isEqualByComparingTo("10");
  }

  // 같은 도입사의 같은 고객 번호라도 환경이 다르면 다른 범위다. 시험 환경의 사용량이 운영 금액에 섞이면 안 된다.
  @Test
  void 다른_환경의_이벤트는_집계하지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    CustomerKey sameCustomerInAnotherEnvironment =
        new CustomerKey(customer.organizationId(), UUID.randomUUID(), customer.customerId());
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(sameCustomerInAnotherEnvironment, "tx-2", "{\"tokens\": 100}");

    assertThat(totalOf(customer, "sum").rawQuantity()).isEqualByComparingTo("1");
  }

  // 숫자인지와 범위 안인지는 넣는 쪽이 정해 이름으로 적어 둔다. 조회는 글자를 보고 다시 판단하지 않는다.
  @Test
  void 십진수_이름에_없는_속성은_숫자로_읽지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    Map<String, Object> row =
        Map.of(
            "organization_id", customer.organizationId(),
            "environment_scope_id", BusinessEnvironmentContext.scopeId(NO_ENVIRONMENT),
            "transaction_id", "tx-1",
            "customer_id", customer.customerId(),
            "type", EVENT_TYPE,
            "properties", "{\"tokens\": 10}",
            "property_texts", Map.of(TARGET_PROPERTY, "10"),
            "occurred_at", ClickHouseDateTime64.textOf(IN_MONTH.toInstant()),
            "received_at", ClickHouseDateTime64.textOf(ACCEPTED_BEFORE_CUTOFF));
    clickHouseGateway.insert("event", List.of(row));

    assertThat(totalOf(customer, "sum")).isNull();
  }

  // ClickHouse의 십진수는 합이 넘쳐도 오류 없이 틀린 값을 낸다. 틀린 값을 내느니 계산하지 않는다.
  @Test
  void 범위를_넘는_숫자가_있으면_계산하지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-fits", "{\"tokens\": 1}");
    store(customer, "tx-oversized", "{\"tokens\": %s}".formatted(BEYOND_DECIMAL_RANGE));

    assertThatThrownBy(() -> totalOf(customer, "sum"))
        .isInstanceOf(UncomputableUsageException.class)
        .hasMessageContaining(TARGET_PROPERTY)
        .hasMessageContaining(customer.customerId().toString());
  }

  @Test
  void count는_범위를_넘는_숫자가_있어도_센다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-fits", "{\"tokens\": 1}");
    store(customer, "tx-oversized", "{\"tokens\": %s}".formatted(BEYOND_DECIMAL_RANGE));

    assertThat(totalOf(customer, "count").rawQuantity()).isEqualByComparingTo("2");
  }

  // 범위를 넘는 숫자는 같은 값인지 견줄 수 없다. 빼고 세면 틀린 수가 조용히 나간다.
  @Test
  void count_distinct는_범위를_넘는_숫자가_있으면_계산하지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-fits", "{\"tokens\": 1}");
    store(customer, "tx-oversized", "{\"tokens\": %s}".formatted(BEYOND_DECIMAL_RANGE));

    assertThatThrownBy(() -> totalOf(customer, "count_distinct"))
        .isInstanceOf(UncomputableUsageException.class);
  }

  // 형에 담기지 않는 숫자를 줄에 세우면 조회가 깨진다. 고장(조회 실패)이 아니라 계산하지 않음으로 답해야 한다.
  @Test
  void median은_십진수_형에_담기지_않는_숫자만_있어도_계산하지_않음으로_답한다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-oversized", "{\"tokens\": %s}".formatted(BEYOND_DECIMAL_TYPE));

    assertThatThrownBy(() -> totalOf(customer, "median"))
        .isInstanceOf(UncomputableUsageException.class)
        .hasMessageContaining(TARGET_PROPERTY);
  }

  // 자리를 정수로 계산하는 범위를 넘으면 틀린 자리를 집는다. 틀린 값을 내느니 계산하지 않는다.
  @Test
  void 백분위의_소수_자릿수가_너무_길면_계산하지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    String percentileOfFortyNineFractionDigits = "50." + "0".repeat(48) + "1";

    assertThatThrownBy(() -> percentileOf(customer, percentileOfFortyNineFractionDigits))
        .isInstanceOf(UncomputableUsageException.class)
        .hasMessageContaining("백분위");
  }

  @Test
  void 백분위의_소수_자릿수가_한도와_같으면_계산한다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(customer, "tx-2", "{\"tokens\": 3}");
    String percentileOfFortyEightFractionDigits = "50." + "0".repeat(48);

    assertThat(percentileOf(customer, percentileOfFortyEightFractionDigits).rawQuantity())
        .isEqualByComparingTo("2");
  }

  @Test
  void 모르는_집계는_계산하지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");

    assertThatThrownBy(() -> totalOf(customer, "mode"))
        .isInstanceOf(UncomputableUsageException.class)
        .hasMessageContaining("mode");
  }

  private static String eventTableDefinition() {
    try (InputStream definition =
        ClickHouseMetricUsageStoreTest.class.getResourceAsStream(EVENT_TABLE_DEFINITION)) {
      return new String(definition.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }
}
