package com.meterengine.metric.repository;

import com.meterengine.global.clickhouse.ClickHouseDateTime64;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.global.clickhouse.ClickHouseRecord;
import com.meterengine.global.math.DecimalFraction;
import com.meterengine.global.security.BusinessEnvironmentContext;
import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.DimensionUsage;
import com.meterengine.metric.entity.BillableMetric;
import com.meterengine.metric.entity.MetricAggregation;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

// ClickHouse의 event 표에서 사용량을 집계한다. 값은 넣을 때 꺼내 둔 열(property_texts 등)에서 읽는다.
// PostgreSQL 구현(BillableMetricUsageRepository)과 자릿수까지 같은 값을 내야 한다.
public class ClickHouseMetricUsageStore implements MetricUsageStore {

  private static final String COUNT = "count";
  private static final Map<String, Function<UsageGroup, Quantity>> QUANTITY_READERS =
      Map.of(
          "sum",
          group -> Quantity.whole(group.decimalSum()),
          COUNT,
          group -> Quantity.whole(group.eventCount()),
          "min",
          group -> Quantity.whole(new BigDecimal(group.smallestText())),
          "max",
          group -> Quantity.whole(new BigDecimal(group.largestText())),
          "avg",
          group -> Quantity.fraction(group.decimalSum(), group.eventCount()));
  private static final TypeReference<Map<String, Object>> DIMENSION_VALUES_TYPE =
      new TypeReference<>() {};

  private static final String EVERY_EVENT = "1";
  private static final String NUMBERS_ONLY = "isNotNull(decimal_value) OR is_oversized";
  private static final String EVERY_CUSTOMER = "";
  private static final String CHOSEN_CUSTOMERS = "AND customer_id IN {customer_ids:Array(UUID)}";

  // 병합 전에는 같은 행이 둘 보일 수 있어 FINAL로 줄인다.
  // 30은 event.sql의 decimal_properties가 약속하는 소수 자릿수다. 그 열에 이름이 있는 값만 십진수로 바꾼다.
  // 조합은 dimension_keys로 묶는다. 숫자는 십진수로 바꾼 글자를 써서 1과 1.0이 같은 조합이 된다.
  // 합의 소수 자릿수는 PostgreSQL처럼 가장 긴 값을 따르므로 글자에서 점 뒤의 길이를 함께 낸다.
  private static final String AGGREGATE =
      """
      SELECT
        customer_id,
        toUInt8(GROUPING(dimension_keys)) AS is_total,
        concat('{', arrayStringConcat(arrayMap(
          (name, text) -> concat(toJSONString(name), ':', text),
          {dimension_properties:Array(String)}, any(dimension_texts)), ','), '}') AS dimension_values,
        count() AS events,
        countIf(is_oversized) AS oversized_events,
        toString(sum(decimal_value)) AS decimal_sum,
        max(fraction_digits) AS sum_fraction_digits,
        argMin(target_text, decimal_value) AS smallest_text,
        argMax(target_text, decimal_value) AS largest_text
      FROM (
        SELECT
          customer_id,
          property_texts[{target_property:String}] AS target_text,
          has(oversized_number_properties, {target_property:String}) AS is_oversized,
          if(has(decimal_properties, {target_property:String}),
             toDecimal256OrNull(target_text, 30), NULL) AS decimal_value,
          if(position(target_text, '.') = 0, 0,
             length(target_text) - position(target_text, '.')) AS fraction_digits,
          arrayMap(
            name -> if(property_texts[name] = '', 'null', property_texts[name]),
            {dimension_properties:Array(String)}) AS dimension_texts,
          arrayMap(
            name -> if(has(decimal_properties, name),
                       ifNull(toString(toDecimal256OrNull(property_texts[name], 30)), property_texts[name]),
                       if(property_texts[name] = '', 'null', property_texts[name])),
            {dimension_properties:Array(String)}) AS dimension_keys
        FROM event FINAL
        WHERE organization_id = {organization_id:UUID}
          AND environment_scope_id = {environment_scope_id:UUID}
          AND type = {event_type:String}
          AND occurred_at >= {occurred_from:DateTime64(6, 'UTC')}
          AND occurred_at < {occurred_before:DateTime64(6, 'UTC')}
          AND received_at < {received_before:DateTime64(6, 'UTC')}
          %s
      )
      WHERE %s
      GROUP BY GROUPING SETS ((customer_id, dimension_keys), (customer_id))
      """;

  private final ClickHouseGateway clickHouseGateway;
  private final JsonMapper jsonMapper;

  public ClickHouseMetricUsageStore(ClickHouseGateway clickHouseGateway, JsonMapper jsonMapper) {
    this.clickHouseGateway = clickHouseGateway;
    this.jsonMapper = jsonMapper;
  }

  @Override
  public AggregatedQuantities aggregate(
      BillableMetric metric,
      OffsetDateTime start,
      OffsetDateTime end,
      OffsetDateTime receivedBefore,
      Collection<UUID> customerIds) {
    Function<UsageGroup, Quantity> quantityReader = quantityReaderOf(metric);
    Map<String, Object> parameters = new HashMap<>();
    parameters.put("target_property", Objects.requireNonNullElse(metric.getTargetProperty(), ""));
    parameters.put("dimension_properties", metric.getDimensionProperties());
    parameters.put("organization_id", metric.getOrganizationId());
    parameters.put(
        "environment_scope_id", BusinessEnvironmentContext.scopeId(metric.getEnvironmentId()));
    parameters.put("event_type", metric.getEventType());
    parameters.put("occurred_from", ClickHouseDateTime64.textOf(start.toInstant()));
    parameters.put("occurred_before", ClickHouseDateTime64.textOf(end.toInstant()));
    parameters.put("received_before", ClickHouseDateTime64.textOf(receivedBefore.toInstant()));
    if (customerIds != null) {
      parameters.put("customer_ids", List.copyOf(customerIds));
    }
    String query =
        AGGREGATE.formatted(
            customerIds == null ? EVERY_CUSTOMER : CHOSEN_CUSTOMERS,
            COUNT.equals(metric.getAggregation()) ? EVERY_EVENT : NUMBERS_ONLY);
    // 래퍼는 행을 읽다 난 예외를 조회 실패로 감싼다. 계산할 수 없다는 판단은 행을 다 읽은 뒤에 한다.
    List<UsageGroup> groups = clickHouseGateway.query(query, parameters, UsageGroup::of);
    Map<UUID, DimensionUsage> totalByCustomerId = new HashMap<>();
    Map<UUID, List<DimensionUsage>> dimensionUsagesByCustomerId = new HashMap<>();
    for (UsageGroup group : groups) {
      requireComputable(group, metric);
      Quantity quantity = quantityReader.apply(group);
      if (group.total()) {
        totalByCustomerId.put(group.customerId(), usage(Map.of(), quantity, metric));
      } else {
        dimensionUsagesByCustomerId
            .computeIfAbsent(group.customerId(), ignored -> new ArrayList<>())
            .add(usage(dimensionValues(group), quantity, metric));
      }
    }
    return new AggregatedQuantities(totalByCustomerId, dimensionUsagesByCustomerId);
  }

  private static Function<UsageGroup, Quantity> quantityReaderOf(BillableMetric metric) {
    Function<UsageGroup, Quantity> quantityReader = QUANTITY_READERS.get(metric.getAggregation());
    if (quantityReader == null) {
      throw new UncomputableUsageException(
          "ClickHouse에서 아직 계산하지 않는 집계다: " + metric.getAggregation());
    }
    return quantityReader;
  }

  // 건수는 값을 읽지 않으므로 범위를 넘는 숫자가 있어도 셀 수 있다.
  private static void requireComputable(UsageGroup group, BillableMetric metric) {
    if (group.oversizedEventCount() > 0 && !COUNT.equals(metric.getAggregation())) {
      throw new UncomputableUsageException(
          "ClickHouse의 십진수 범위를 넘는 숫자가 %d건 있다: 속성 %s, 고객 %s"
              .formatted(
                  group.oversizedEventCount(), metric.getTargetProperty(), group.customerId()));
    }
  }

  private Map<String, Object> dimensionValues(UsageGroup group) {
    return jsonMapper.readValue(group.dimensionValuesJson(), DIMENSION_VALUES_TYPE);
  }

  private static DimensionUsage usage(
      Map<String, Object> dimensionValues, Quantity quantity, BillableMetric metric) {
    return new DimensionUsage(
        dimensionValues,
        MetricAggregation.transform(
            quantity.raw(), quantity.numerator(), quantity.denominator(), metric),
        quantity.raw(),
        quantity.numerator(),
        quantity.denominator());
  }

  // 조회 결과의 한 줄이다. 고객 전체이거나 고객의 속성 값 조합 하나다.
  private record UsageGroup(
      UUID customerId,
      boolean total,
      String dimensionValuesJson,
      long events,
      long oversizedEventCount,
      String decimalSumText,
      long sumFractionDigits,
      String smallestText,
      String largestText) {

    static UsageGroup of(ClickHouseRecord record) {
      return new UsageGroup(
          record.uuid("customer_id"),
          record.integer("is_total") == 1,
          record.string("dimension_values"),
          record.integer("events"),
          record.integer("oversized_events"),
          record.string("decimal_sum"),
          record.integer("sum_fraction_digits"),
          record.string("smallest_text"),
          record.string("largest_text"));
    }

    // ClickHouse는 십진수를 글자로 낼 때 끝의 0을 지운다. 자릿수를 되돌린다.
    BigDecimal decimalSum() {
      return new BigDecimal(decimalSumText).setScale(Math.toIntExact(sumFractionDigits));
    }

    BigDecimal eventCount() {
      return BigDecimal.valueOf(events);
    }
  }

  // 평균은 나누어떨어지지 않을 수 있어 분자와 분모를 따로 들고 다닌다.
  private record Quantity(BigDecimal raw, BigDecimal numerator, BigDecimal denominator) {

    static Quantity whole(BigDecimal value) {
      return new Quantity(value, value, BigDecimal.ONE);
    }

    static Quantity fraction(BigDecimal numerator, BigDecimal denominator) {
      return new Quantity(
          new DecimalFraction(numerator, denominator).decimalValue(0), numerator, denominator);
    }
  }
}
