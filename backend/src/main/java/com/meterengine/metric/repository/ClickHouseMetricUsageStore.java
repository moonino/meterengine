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
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

// ClickHouse의 event 표에서 사용량을 집계한다. 값은 넣을 때 꺼내 둔 열(property_texts 등)에서 읽는다.
// PostgreSQL 구현(BillableMetricUsageRepository)과 자릿수까지 같은 값을 내야 한다.
public class ClickHouseMetricUsageStore implements MetricUsageStore {

  private static final String COUNT = "count";
  private static final String EVERY_EVENT = "1";
  private static final String NUMBERS_ONLY = "isNotNull(decimal_value) OR is_oversized";
  private static final String DISTINCT_COUNTABLE = "isNotNull(distinct_key) OR is_oversized";

  private static final QuantityColumn EVENT_COUNT = new QuantityColumn("events", "count()");
  private static final QuantityColumn DECIMAL_SUM =
      new QuantityColumn("decimal_sum", "sum(decimal_value)");
  // 합의 소수 자릿수는 PostgreSQL처럼 가장 긴 값을 따른다. ClickHouse는 십진수를 글자로 낼 때 끝의 0을 지운다.
  private static final QuantityColumn SUM_FRACTION_DIGITS =
      new QuantityColumn("sum_fraction_digits", "max(fraction_digits)");
  // 가장 작은(큰) 값은 글자 그대로 돌려줘 자릿수를 지킨다.
  private static final QuantityColumn SMALLEST_TEXT =
      new QuantityColumn("smallest_text", "argMin(target_text, decimal_value)");
  private static final QuantityColumn LARGEST_TEXT =
      new QuantityColumn("largest_text", "argMax(target_text, decimal_value)");
  private static final QuantityColumn DISTINCT_VALUE_COUNT =
      new QuantityColumn("distinct_values", "uniqExact(distinct_key)");
  // 발생 시각이 같으면 거래 번호로 가른다. ClickHouse는 글자를 바이트 순서로 견줘 PostgreSQL의 COLLATE "C"와 같다.
  private static final QuantityColumn FIRST_TEXT =
      new QuantityColumn("first_text", "argMin(target_text, (occurred_at, transaction_id))");
  private static final QuantityColumn LAST_TEXT =
      new QuantityColumn("last_text", "argMax(target_text, (occurred_at, transaction_id))");

  // 숫자를 크기순으로 세운 줄에서 백분위 자리의 바로 아래와 위에 있는 값이다. 자리는 0부터 세고 ClickHouse의 배열은 1부터 센다.
  // 줄에는 숫자만 선다. 자리 = (숫자의 수 - 1) x 백분위 x 0.01을 분수(percentile_numerator / percentile_denominator)로
  // 받아 정수로만 계산한다.
  private static final String VALUES_IN_ORDER =
      "arraySort(text -> toDecimal256(text, 30), groupArrayIf(target_text, isNotNull(decimal_value)))";
  private static final String SCALED_POSITION =
      "(toUInt256(count()) - 1) * {percentile_numerator:UInt256}";
  private static final String POSITION_FLOOR =
      "intDiv(%s, {percentile_denominator:UInt256})".formatted(SCALED_POSITION);
  private static final QuantityColumn LOWER_TEXT =
      new QuantityColumn(
          "lower_text",
          "arrayElement(%s, toUInt64(%s) + 1)".formatted(VALUES_IN_ORDER, POSITION_FLOOR));
  private static final QuantityColumn UPPER_TEXT =
      new QuantityColumn(
          "upper_text",
          "arrayElement(%s, toUInt64(%s) + 1 + (%s %% {percentile_denominator:UInt256} != 0))"
              .formatted(VALUES_IN_ORDER, POSITION_FLOOR, SCALED_POSITION));
  private static final BigDecimal MEDIAN_PERCENTILE = new BigDecimal("50");
  private static final BigDecimal PERCENT = new BigDecimal("0.01");
  // 자리를 UInt256(77자리)로 계산한다. 숫자의 수가 20자리까지 갈 수 있어 자리의 소수부는 50자리(백분위로는 소수 48자리)까지만 받는다.
  private static final int MAX_POSITION_FRACTION_DIGITS = 50;

  private static final Map<String, UsageAggregation> AGGREGATION_BY_NAME =
      Map.of(
          "sum",
          new UsageAggregation(
              NUMBERS_ONLY,
              List.of(DECIMAL_SUM, SUM_FRACTION_DIGITS),
              group -> Quantity.whole(decimalSumOf(group))),
          COUNT,
          new UsageAggregation(
              EVERY_EVENT,
              List.of(EVENT_COUNT),
              group -> Quantity.whole(group.decimal(EVENT_COUNT))),
          "min",
          new UsageAggregation(
              NUMBERS_ONLY,
              List.of(SMALLEST_TEXT),
              group -> Quantity.whole(group.decimal(SMALLEST_TEXT))),
          "max",
          new UsageAggregation(
              NUMBERS_ONLY,
              List.of(LARGEST_TEXT),
              group -> Quantity.whole(group.decimal(LARGEST_TEXT))),
          "avg",
          new UsageAggregation(
              NUMBERS_ONLY,
              List.of(DECIMAL_SUM, SUM_FRACTION_DIGITS, EVENT_COUNT),
              group -> Quantity.fraction(decimalSumOf(group), group.decimal(EVENT_COUNT))),
          "count_distinct",
          new UsageAggregation(
              DISTINCT_COUNTABLE,
              List.of(DISTINCT_VALUE_COUNT),
              group -> Quantity.whole(group.decimal(DISTINCT_VALUE_COUNT))),
          "first",
          new UsageAggregation(
              NUMBERS_ONLY,
              List.of(FIRST_TEXT),
              group -> Quantity.whole(group.decimal(FIRST_TEXT))),
          "last",
          new UsageAggregation(
              NUMBERS_ONLY, List.of(LAST_TEXT), group -> Quantity.whole(group.decimal(LAST_TEXT))));
  private static final TypeReference<Map<String, Object>> DIMENSION_VALUES_TYPE =
      new TypeReference<>() {};

  private static final String EVERY_CUSTOMER = "";
  private static final String CHOSEN_CUSTOMERS = "AND customer_id IN {customer_ids:Array(UUID)}";

  // 병합 전에는 같은 행이 둘 보일 수 있어 FINAL로 줄인다.
  // 30은 event.sql의 decimal_properties가 약속하는 소수 자릿수다. 그 열에 이름이 있는 값만 십진수로 바꾼다.
  // 조합은 dimension_keys로 묶는다. 숫자는 십진수로 바꾼 글자를 써서 1과 1.0이 같은 조합이 된다.
  // 수량을 내는 열은 집계마다 다르다(UsageAggregation). 쓰지 않는 계산을 조회에 넣지 않는다.
  // distinct_key는 같은 값인지 견주는 글자다. 숫자와 글자와 참거짓만 세고, 숫자는 1과 1.0이 같은 값이다.
  private static final String AGGREGATE =
      """
      SELECT
        customer_id,
        toUInt8(GROUPING(dimension_keys)) AS is_total,
        concat('{', arrayStringConcat(arrayMap(
          (name, text) -> concat(toJSONString(name), ':', text),
          {dimension_properties:Array(String)}, any(dimension_texts)), ','), '}') AS dimension_values,
        countIf(is_oversized) AS oversized_events,
        %s
      FROM (
        SELECT
          customer_id,
          occurred_at,
          transaction_id,
          property_texts[{target_property:String}] AS target_text,
          has(oversized_number_properties, {target_property:String}) AS is_oversized,
          if(has(decimal_properties, {target_property:String}),
             toDecimal256OrNull(target_text, 30), NULL) AS decimal_value,
          if(position(target_text, '.') = 0, 0,
             length(target_text) - position(target_text, '.')) AS fraction_digits,
          multiIf(isNotNull(decimal_value), toString(decimal_value),
                  startsWith(target_text, '"') OR target_text IN ('true', 'false'), target_text,
                  NULL) AS distinct_key,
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
    UsageAggregation aggregation = aggregationOf(metric);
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
    parameters.putAll(aggregation.parameterByName());
    String query =
        AGGREGATE.formatted(
            aggregation.selectedQuantityColumns(),
            customerIds == null ? EVERY_CUSTOMER : CHOSEN_CUSTOMERS,
            aggregation.eligibleEvents());
    // 래퍼는 행을 읽다 난 예외를 조회 실패로 감싼다. 계산할 수 없다는 판단은 행을 다 읽은 뒤에 한다.
    List<UsageGroup> groups =
        clickHouseGateway.query(
            query, parameters, record -> UsageGroup.of(record, aggregation.quantityColumns()));
    Map<UUID, DimensionUsage> totalByCustomerId = new HashMap<>();
    Map<UUID, List<DimensionUsage>> dimensionUsagesByCustomerId = new HashMap<>();
    for (UsageGroup group : groups) {
      requireComputable(group, metric);
      Quantity quantity = aggregation.quantityReader().apply(group);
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

  private static UsageAggregation aggregationOf(BillableMetric metric) {
    return switch (metric.getAggregation()) {
      case "median" -> percentileAggregation(MEDIAN_PERCENTILE);
      case "percentile" -> percentileAggregation(metric.getPercentile());
      default -> namedAggregation(metric.getAggregation());
    };
  }

  private static UsageAggregation namedAggregation(String name) {
    UsageAggregation aggregation = AGGREGATION_BY_NAME.get(name);
    if (aggregation == null) {
      throw new UncomputableUsageException("ClickHouse에서 계산하지 않는 집계다: " + name);
    }
    return aggregation;
  }

  // PostgreSQL 구현과 같은 식이다: 자리의 아래 값 + (위 값 - 아래 값) x 자리의 소수부. 자릿수도 그 식을 따른다.
  private static UsageAggregation percentileAggregation(BigDecimal percentile) {
    // 지수로 적은 백분위(1E+2)는 소수 자릿수가 음수다. PostgreSQL은 100으로 읽는다.
    BigDecimal positionPerNumber =
        percentile.setScale(Math.max(percentile.scale(), 0)).multiply(PERCENT);
    if (positionPerNumber.scale() > MAX_POSITION_FRACTION_DIGITS) {
      throw new UncomputableUsageException(
          "ClickHouse에서 계산하기에는 백분위의 소수 자릿수가 너무 길다: " + percentile.toPlainString());
    }
    return new UsageAggregation(
        NUMBERS_ONLY,
        List.of(EVENT_COUNT, LOWER_TEXT, UPPER_TEXT),
        group -> {
          BigDecimal position =
              group.decimal(EVENT_COUNT).subtract(BigDecimal.ONE).multiply(positionPerNumber);
          BigDecimal fraction = position.subtract(position.setScale(0, RoundingMode.FLOOR));
          BigDecimal lower = group.decimal(LOWER_TEXT);
          return Quantity.whole(
              lower.add(group.decimal(UPPER_TEXT).subtract(lower).multiply(fraction)));
        },
        Map.of(
            "percentile_numerator",
            positionPerNumber.unscaledValue().toString(),
            "percentile_denominator",
            BigInteger.TEN.pow(positionPerNumber.scale()).toString()));
  }

  private static BigDecimal decimalSumOf(UsageGroup group) {
    return group.decimal(DECIMAL_SUM).setScale(group.decimal(SUM_FRACTION_DIGITS).intValueExact());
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

  // 집계마다 다른 것이다: 집계에 넣을 이벤트, 조회에 더할 열, 그 열에서 수량을 읽는 방법, 그 열이 쓰는 매개변수.
  private record UsageAggregation(
      String eligibleEvents,
      List<QuantityColumn> quantityColumns,
      Function<UsageGroup, Quantity> quantityReader,
      Map<String, Object> parameterByName) {

    UsageAggregation(
        String eligibleEvents,
        List<QuantityColumn> quantityColumns,
        Function<UsageGroup, Quantity> quantityReader) {
      this(eligibleEvents, quantityColumns, quantityReader, Map.of());
    }

    String selectedQuantityColumns() {
      return quantityColumns.stream()
          .map(QuantityColumn::selected)
          .collect(Collectors.joining(",\n"));
    }
  }

  // 수량을 내는 데 쓰는 열 하나다. 값을 글자로 받아 자릿수를 잃지 않는다.
  private record QuantityColumn(String name, String expression) {

    String selected() {
      return "toString(%s) AS %s".formatted(expression, name);
    }
  }

  // 조회 결과의 한 줄이다. 고객 전체이거나 고객의 속성 값 조합 하나다.
  private record UsageGroup(
      UUID customerId,
      boolean total,
      String dimensionValuesJson,
      long oversizedEventCount,
      Map<QuantityColumn, String> textByQuantityColumn) {

    static UsageGroup of(ClickHouseRecord record, List<QuantityColumn> quantityColumns) {
      Map<QuantityColumn, String> textByQuantityColumn = new HashMap<>();
      for (QuantityColumn column : quantityColumns) {
        textByQuantityColumn.put(column, record.string(column.name()));
      }
      return new UsageGroup(
          record.uuid("customer_id"),
          record.integer("is_total") == 1,
          record.string("dimension_values"),
          record.integer("oversized_events"),
          textByQuantityColumn);
    }

    BigDecimal decimal(QuantityColumn column) {
      return new BigDecimal(textByQuantityColumn.get(column));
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
