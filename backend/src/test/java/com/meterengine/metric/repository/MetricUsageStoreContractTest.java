package com.meterengine.metric.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.meterengine.customer.api.CustomerKey;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.repository.EventStore;
import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.DimensionUsage;
import com.meterengine.metric.entity.BillableMetric;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

// 사용량을 집계해 읽는 구현이 모두 지켜야 하는 동작이다. 금액의 근거라 읽는 곳을 옮겨도 값이 같아야 한다.
// event는 지울 수 없는 표라 넣은 행을 되돌려야 한다. 시험 메서드가 선언된 이 클래스에 붙여야 되돌려진다.
@Transactional
abstract class MetricUsageStoreContractTest {

  protected static final String EVENT_TYPE = "llm_request";
  protected static final String TARGET_PROPERTY = "tokens";
  private static final String DIMENSION_PROPERTY = "model";
  private static final OffsetDateTime MONTH_START =
      OffsetDateTime.parse("2026-12-01T00:00:00+09:00");
  private static final OffsetDateTime MONTH_END = OffsetDateTime.parse("2027-01-01T00:00:00+09:00");
  protected static final OffsetDateTime IN_MONTH = MONTH_START.plusDays(10);
  private static final OffsetDateTime CUTOFF = MONTH_END.plusDays(3);
  protected static final Instant ACCEPTED_BEFORE_CUTOFF = IN_MONTH.plusSeconds(1).toInstant();
  private static final Collection<UUID> EVERY_CUSTOMER = null;

  protected abstract MetricUsageStore metricUsageStore();

  // metricUsageStore()가 읽는 저장소에 이벤트를 넣는다.
  protected abstract EventStore eventStore();

  // 저장소가 이벤트를 받을 수 있는 고객을 새 도입사에 만들어 돌려준다.
  protected abstract CustomerKey customerOfNewOrganization();

  protected abstract CustomerKey anotherCustomerOfSameOrganization(CustomerKey customer);

  @Test
  void sum은_숫자를_자릿수_그대로_더한다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 0.1234567890123456789}");
    store(customer, "tx-2", "{\"tokens\": 123456789012345678901234567890}");

    assertThat(totalOf(customer, "sum").rawQuantity())
        .isEqualByComparingTo("123456789012345678901234567890.1234567890123456789");
  }

  // 단위로 나눌 때 원본의 소수 자릿수를 쓴다. 자릿수가 달라지면 나눈 값의 자릿수가 달라진다.
  @Test
  void sum의_소수_자릿수는_가장_긴_값을_따른다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1.50}");
    store(customer, "tx-2", "{\"tokens\": 2.5}");

    assertThat(totalOf(customer, "sum").rawQuantity()).isEqualTo(new BigDecimal("4.00"));
  }

  @Test
  void sum은_숫자가_아닌_값을_더하지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-number", "{\"tokens\": 10}");
    store(customer, "tx-text", "{\"tokens\": \"7\"}");
    store(customer, "tx-boolean", "{\"tokens\": true}");
    store(customer, "tx-missing", "{\"other\": 5}");

    assertThat(totalOf(customer, "sum").rawQuantity()).isEqualByComparingTo("10");
  }

  @Test
  void 안쪽_객체의_같은_이름은_읽지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"a\": {\"tokens\": 9}, \"tokens\": 1}");

    assertThat(totalOf(customer, "sum").rawQuantity()).isEqualByComparingTo("1");
  }

  @Test
  void count는_대상_속성이_없는_이벤트도_센다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-number", "{\"tokens\": 10}");
    store(customer, "tx-text", "{\"tokens\": \"7\"}");
    store(customer, "tx-missing", "{\"other\": 5}");

    assertThat(totalOf(customer, "count").rawQuantity()).isEqualByComparingTo("3");
  }

  @Test
  void min은_가장_작은_숫자를_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": -0.000000000000000001}");
    store(customer, "tx-2", "{\"tokens\": 0}");

    assertThat(totalOf(customer, "min").rawQuantity())
        .isEqualByComparingTo("-0.000000000000000001");
  }

  @Test
  void max는_가장_큰_숫자를_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 99999999999999999999.5}");
    store(customer, "tx-2", "{\"tokens\": 99999999999999999999.4}");

    assertThat(totalOf(customer, "max").rawQuantity())
        .isEqualByComparingTo("99999999999999999999.5");
  }

  // 평균은 나누어떨어지지 않을 수 있다. 금액 계산이 분수 그대로 쓰도록 합과 건수를 따로 낸다.
  @Test
  void avg는_합과_건수를_분자와_분모로_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(customer, "tx-2", "{\"tokens\": 1}");
    store(customer, "tx-3", "{\"tokens\": 2}");

    DimensionUsage average = totalOf(customer, "avg");

    assertThat(average.rawQuantityNumerator()).isEqualByComparingTo("4");
    assertThat(average.rawQuantityDenominator()).isEqualByComparingTo("3");
  }

  @Test
  void avg는_숫자가_아닌_값을_분모에_넣지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 4}");
    store(customer, "tx-text", "{\"tokens\": \"7\"}");
    store(customer, "tx-missing", "{\"other\": 5}");

    assertThat(totalOf(customer, "avg").rawQuantityDenominator()).isEqualByComparingTo("1");
  }

  @Test
  void count_distinct는_서로_다른_값의_수를_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": \"seoul\"}");
    store(customer, "tx-2", "{\"tokens\": \"seoul\"}");
    store(customer, "tx-3", "{\"tokens\": \"busan\"}");

    assertThat(totalOf(customer, "count_distinct").rawQuantity()).isEqualTo(new BigDecimal("2"));
  }

  @Test
  void count_distinct는_적힌_모양이_달라도_같은_숫자는_한_번만_센다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(customer, "tx-2", "{\"tokens\": 1.0}");
    store(customer, "tx-3", "{\"tokens\": 1.00}");

    assertThat(totalOf(customer, "count_distinct").rawQuantity()).isEqualByComparingTo("1");
  }

  @Test
  void count_distinct는_종류가_다르면_다른_값으로_센다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-number", "{\"tokens\": 1}");
    store(customer, "tx-number-text", "{\"tokens\": \"1\"}");
    store(customer, "tx-boolean", "{\"tokens\": true}");
    store(customer, "tx-boolean-text", "{\"tokens\": \"true\"}");

    assertThat(totalOf(customer, "count_distinct").rawQuantity()).isEqualByComparingTo("4");
  }

  @Test
  void count_distinct는_숫자와_글자와_참거짓이_아닌_값을_세지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-number", "{\"tokens\": 5}");
    store(customer, "tx-null", "{\"tokens\": null}");
    store(customer, "tx-object", "{\"tokens\": {\"a\": 1}}");
    store(customer, "tx-array", "{\"tokens\": [1]}");
    store(customer, "tx-missing", "{\"other\": 5}");

    assertThat(totalOf(customer, "count_distinct").rawQuantity()).isEqualByComparingTo("1");
  }

  // 거래 번호의 순서를 발생 순서와 반대로 둔다. 발생 시각을 먼저 봐야 통과한다.
  @Test
  void first는_가장_먼저_발생한_이벤트의_숫자를_자릿수_그대로_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    storeOccurredAt(customer, "tx-1-later", "{\"tokens\": 2.5}", IN_MONTH.plusSeconds(1));
    storeOccurredAt(customer, "tx-2-earlier", "{\"tokens\": 1.50}", IN_MONTH);

    assertThat(totalOf(customer, "first").rawQuantity()).isEqualTo(new BigDecimal("1.50"));
  }

  // 거래 번호는 바이트 순서로 견준다. 대문자 B가 소문자 a보다 앞이다.
  @Test
  void first는_발생_시각이_같으면_거래_번호가_앞선_이벤트를_고른다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "a", "{\"tokens\": 1}");
    store(customer, "B", "{\"tokens\": 2}");

    assertThat(totalOf(customer, "first").rawQuantity()).isEqualByComparingTo("2");
  }

  @Test
  void first는_숫자가_아닌_값을_건너뛴다() {
    CustomerKey customer = customerOfNewOrganization();
    storeOccurredAt(customer, "tx-text", "{\"tokens\": \"7\"}", IN_MONTH);
    storeOccurredAt(customer, "tx-number", "{\"tokens\": 3}", IN_MONTH.plusSeconds(1));

    assertThat(totalOf(customer, "first").rawQuantity()).isEqualByComparingTo("3");
  }

  @Test
  void last는_가장_늦게_발생한_이벤트의_숫자를_자릿수_그대로_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    storeOccurredAt(customer, "tx-1-later", "{\"tokens\": 2.50}", IN_MONTH.plusSeconds(1));
    storeOccurredAt(customer, "tx-2-earlier", "{\"tokens\": 1.5}", IN_MONTH);

    assertThat(totalOf(customer, "last").rawQuantity()).isEqualTo(new BigDecimal("2.50"));
  }

  @Test
  void last는_발생_시각이_같으면_거래_번호가_뒤선_이벤트를_고른다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "a", "{\"tokens\": 1}");
    store(customer, "B", "{\"tokens\": 2}");

    assertThat(totalOf(customer, "last").rawQuantity()).isEqualByComparingTo("1");
  }

  // 가운데 자리는 (값의 수 - 1) x 50 x 0.01이다. 자리가 정수여도 결과의 소수 자릿수는 그 곱을 따른다.
  @Test
  void median은_값이_홀수_개면_가운데_값을_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(customer, "tx-2", "{\"tokens\": 3}");
    store(customer, "tx-3", "{\"tokens\": 2}");

    assertThat(totalOf(customer, "median").rawQuantity()).isEqualTo(new BigDecimal("2.00"));
  }

  @Test
  void median은_값이_짝수_개면_가운데_두_값의_사이를_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 20}");
    store(customer, "tx-2", "{\"tokens\": 10}");

    assertThat(totalOf(customer, "median").rawQuantity()).isEqualTo(new BigDecimal("15.00"));
  }

  // 글자 순서로 세우면 9가 100보다 뒤에 온다.
  @Test
  void median은_값을_숫자_크기로_줄_세운다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 100}");
    store(customer, "tx-2", "{\"tokens\": 9}");
    store(customer, "tx-3", "{\"tokens\": 10}");

    assertThat(totalOf(customer, "median").rawQuantity()).isEqualByComparingTo("10");
  }

  @Test
  void median은_숫자가_아닌_값을_줄에_넣지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(customer, "tx-text", "{\"tokens\": \"2\"}");
    store(customer, "tx-3", "{\"tokens\": 5}");

    assertThat(totalOf(customer, "median").rawQuantity()).isEqualByComparingTo("3");
  }

  // 자리는 (5 - 1) x 95 x 0.01 = 3.80이다. 넷째 값 40에서 다섯째 값 50 쪽으로 0.80만큼 간다.
  @Test
  void percentile은_자리의_두_값_사이를_비율대로_메운다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 50}");
    store(customer, "tx-2", "{\"tokens\": 10}");
    store(customer, "tx-3", "{\"tokens\": 40}");
    store(customer, "tx-4", "{\"tokens\": 20}");
    store(customer, "tx-5", "{\"tokens\": 30}");

    assertThat(percentileOf(customer, "95").rawQuantity()).isEqualTo(new BigDecimal("48.00"));
  }

  @Test
  void percentile의_소수_자릿수는_값과_자리의_자릿수를_더한_만큼이다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1.5}");
    store(customer, "tx-2", "{\"tokens\": 2.25}");

    assertThat(percentileOf(customer, "50").rawQuantity()).isEqualTo(new BigDecimal("1.8750"));
  }

  @Test
  void percentile이_0이면_가장_작은_값을_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 7}");
    store(customer, "tx-2", "{\"tokens\": 3}");

    assertThat(percentileOf(customer, "0").rawQuantity()).isEqualByComparingTo("3");
  }

  @Test
  void percentile이_100이면_가장_큰_값을_낸다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 7}");
    store(customer, "tx-2", "{\"tokens\": 3}");

    assertThat(percentileOf(customer, "100").rawQuantity()).isEqualByComparingTo("7");
  }

  @Test
  void percentile은_소수로_적은_백분위도_그대로_계산한다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 0}");
    store(customer, "tx-2", "{\"tokens\": 1000}");

    assertThat(percentileOf(customer, "99.5").rawQuantity()).isEqualTo(new BigDecimal("995.000"));
  }

  @Test
  void percentile은_긴_숫자도_자릿수를_잃지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 9007199254740993.000000000000000001}");
    store(customer, "tx-2", "{\"tokens\": 9007199254740993.000000000000000003}");

    assertThat(percentileOf(customer, "50").rawQuantity())
        .isEqualByComparingTo("9007199254740993.000000000000000002");
  }

  // 100을 지수로 적으면 BigDecimal의 소수 자릿수가 음수다. 그래도 100으로 적은 것과 답이 같아야 한다.
  @Test
  void percentile은_백분위를_지수로_적어도_답의_자릿수가_같다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(customer, "tx-2", "{\"tokens\": 2}");

    assertThat(percentileOf(customer, "1E+2").rawQuantity()).isEqualTo(new BigDecimal("2.00"));
  }

  @Test
  void 숫자인_값이_하나도_없는_고객은_sum의_결과에_없다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-text", "{\"tokens\": \"7\"}");

    AggregatedQuantities quantities =
        aggregate(metric(customer, "sum", List.of()), CUTOFF, EVERY_CUSTOMER);

    assertThat(quantities.totalByCustomerId()).isEmpty();
  }

  @Test
  void 속성_값_조합마다_나눠_집계한다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 10, \"model\": \"opus\"}");
    store(customer, "tx-2", "{\"tokens\": 20, \"model\": \"opus\"}");
    store(customer, "tx-3", "{\"tokens\": 5, \"model\": \"haiku\"}");

    List<DimensionUsage> usages = dimensionUsagesOf(customer, "sum");

    assertThat(usages)
        .extracting(
            usage -> usage.dimensionValues().get(DIMENSION_PROPERTY),
            usage -> usage.rawQuantity().intValueExact())
        .containsExactlyInAnyOrder(tuple("opus", 30), tuple("haiku", 5));
  }

  @Test
  void 조합별로_나눠도_고객_전체는_모든_이벤트를_집계한다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 10, \"model\": \"opus\"}");
    store(customer, "tx-2", "{\"tokens\": 5, \"model\": \"haiku\"}");

    AggregatedQuantities quantities =
        aggregate(metric(customer, "sum", List.of(DIMENSION_PROPERTY)), CUTOFF, EVERY_CUSTOMER);

    assertThat(quantities.totalByCustomerId().get(customer.customerId()).rawQuantity())
        .isEqualByComparingTo("15");
  }

  @Test
  void 숫자인_속성_값은_적힌_모양이_달라도_같은_조합으로_묶는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 10, \"model\": 1}");
    store(customer, "tx-2", "{\"tokens\": 20, \"model\": 1.0}");

    List<DimensionUsage> usages = dimensionUsagesOf(customer, "sum");

    assertThat(usages)
        .singleElement()
        .extracting(DimensionUsage::rawQuantity)
        .isEqualTo(new BigDecimal("30"));
  }

  @Test
  void 조합을_나누는_속성이_없는_이벤트는_값이_없는_조합으로_묶는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 10}");

    List<DimensionUsage> usages = dimensionUsagesOf(customer, "sum");

    assertThat(usages)
        .singleElement()
        .extracting(DimensionUsage::dimensionValues)
        .isEqualTo(valueless(DIMENSION_PROPERTY));
  }

  @Test
  void 집계_마감_시각과_같거나_늦게_받은_이벤트는_빼고_집계한다() {
    CustomerKey customer = customerOfNewOrganization();
    store(
        insertion(
            customer,
            "tx-before",
            EVENT_TYPE,
            "{\"tokens\": 1}",
            IN_MONTH,
            CUTOFF.toInstant().minusNanos(1000)));
    store(
        insertion(customer, "tx-at", EVENT_TYPE, "{\"tokens\": 10}", IN_MONTH, CUTOFF.toInstant()));
    store(
        insertion(
            customer,
            "tx-after",
            EVENT_TYPE,
            "{\"tokens\": 100}",
            IN_MONTH,
            CUTOFF.toInstant().plusSeconds(1)));

    assertThat(totalOf(customer, "sum").rawQuantity()).isEqualByComparingTo("1");
  }

  @Test
  void 그_달의_시작에_발생한_이벤트는_넣고_끝에_발생한_이벤트는_뺀다() {
    CustomerKey customer = customerOfNewOrganization();
    store(
        insertion(
            customer,
            "tx-before",
            EVENT_TYPE,
            "{\"tokens\": 1000}",
            MONTH_START.minusNanos(1000),
            ACCEPTED_BEFORE_CUTOFF));
    store(
        insertion(
            customer,
            "tx-start",
            EVENT_TYPE,
            "{\"tokens\": 1}",
            MONTH_START,
            ACCEPTED_BEFORE_CUTOFF));
    store(
        insertion(
            customer,
            "tx-last",
            EVENT_TYPE,
            "{\"tokens\": 10}",
            MONTH_END.minusNanos(1000),
            ACCEPTED_BEFORE_CUTOFF));
    store(
        insertion(
            customer,
            "tx-end",
            EVENT_TYPE,
            "{\"tokens\": 100}",
            MONTH_END,
            ACCEPTED_BEFORE_CUTOFF));

    assertThat(totalOf(customer, "sum").rawQuantity()).isEqualByComparingTo("11");
  }

  @Test
  void 다른_종류의_이벤트는_집계하지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(
        insertion(
            customer,
            "tx-other",
            "network_traffic",
            "{\"tokens\": 100}",
            IN_MONTH,
            ACCEPTED_BEFORE_CUTOFF));

    assertThat(totalOf(customer, "sum").rawQuantity()).isEqualByComparingTo("1");
  }

  @Test
  void 다른_도입사의_이벤트는_집계하지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(customerOfNewOrganization(), "tx-1", "{\"tokens\": 100}");

    AggregatedQuantities quantities =
        aggregate(metric(customer, "sum", List.of()), CUTOFF, EVERY_CUSTOMER);

    assertThat(quantities.totalByCustomerId()).containsOnlyKeys(customer.customerId());
  }

  @Test
  void 고객마다_따로_집계한다() {
    CustomerKey customer = customerOfNewOrganization();
    CustomerKey another = anotherCustomerOfSameOrganization(customer);
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(another, "tx-2", "{\"tokens\": 100}");

    AggregatedQuantities quantities =
        aggregate(metric(customer, "sum", List.of()), CUTOFF, EVERY_CUSTOMER);

    assertThat(quantities.totalByCustomerId().get(customer.customerId()).rawQuantity())
        .isEqualByComparingTo("1");
    assertThat(quantities.totalByCustomerId().get(another.customerId()).rawQuantity())
        .isEqualByComparingTo("100");
  }

  @Test
  void 고객을_고르면_그_고객만_집계한다() {
    CustomerKey customer = customerOfNewOrganization();
    CustomerKey another = anotherCustomerOfSameOrganization(customer);
    store(customer, "tx-1", "{\"tokens\": 1}");
    store(another, "tx-2", "{\"tokens\": 100}");

    AggregatedQuantities quantities =
        aggregate(metric(customer, "sum", List.of()), CUTOFF, List.of(another.customerId()));

    assertThat(quantities.totalByCustomerId()).containsOnlyKeys(another.customerId());
  }

  @Test
  void 집계할_이벤트가_없는_고객은_결과에_없다() {
    CustomerKey customer = customerOfNewOrganization();

    AggregatedQuantities quantities =
        aggregate(metric(customer, "sum", List.of(DIMENSION_PROPERTY)), CUTOFF, EVERY_CUSTOMER);

    assertThat(quantities.totalByCustomerId()).isEmpty();
    assertThat(quantities.dimensionUsagesByCustomerId()).isEmpty();
  }

  protected DimensionUsage totalOf(CustomerKey customer, String aggregation) {
    return aggregate(metric(customer, aggregation, List.of()), CUTOFF, EVERY_CUSTOMER)
        .totalByCustomerId()
        .get(customer.customerId());
  }

  protected DimensionUsage percentileOf(CustomerKey customer, String percentile) {
    BillableMetric metric =
        new BillableMetric(
            customer.organizationId(),
            "metric",
            "지표",
            EVENT_TYPE,
            "percentile",
            TARGET_PROPERTY,
            List.of(),
            BigDecimal.ONE,
            "none",
            0,
            new BigDecimal(percentile));
    return aggregate(metric, CUTOFF, EVERY_CUSTOMER).totalByCustomerId().get(customer.customerId());
  }

  private List<DimensionUsage> dimensionUsagesOf(CustomerKey customer, String aggregation) {
    return aggregate(
            metric(customer, aggregation, List.of(DIMENSION_PROPERTY)), CUTOFF, EVERY_CUSTOMER)
        .dimensionUsagesByCustomerId()
        .get(customer.customerId());
  }

  private AggregatedQuantities aggregate(
      BillableMetric metric, OffsetDateTime receivedBefore, Collection<UUID> customerIds) {
    return metricUsageStore()
        .aggregate(metric, MONTH_START, MONTH_END, receivedBefore, customerIds);
  }

  private static BillableMetric metric(
      CustomerKey customer, String aggregation, List<String> dimensionProperties) {
    return new BillableMetric(
        customer.organizationId(),
        "metric",
        "지표",
        EVENT_TYPE,
        aggregation,
        TARGET_PROPERTY,
        dimensionProperties);
  }

  protected void store(CustomerKey customer, String transactionId, String properties) {
    storeOccurredAt(customer, transactionId, properties, IN_MONTH);
  }

  private void storeOccurredAt(
      CustomerKey customer, String transactionId, String properties, OffsetDateTime occurredAt) {
    store(
        insertion(
            customer, transactionId, EVENT_TYPE, properties, occurredAt, ACCEPTED_BEFORE_CUTOFF));
  }

  private void store(EventMessageInsertion insertion) {
    eventStore().insertAllMessagesIfAbsent(List.of(insertion));
  }

  // 저장소는 받은 JSON 글자(properties)를 넣는다. 메시지의 속성 맵은 저장에 쓰이지 않아 비워 둔다.
  private static EventMessageInsertion insertion(
      CustomerKey customer,
      String transactionId,
      String type,
      String properties,
      OffsetDateTime occurredAt,
      Instant acceptedAt) {
    EventIngestMessage message =
        new EventIngestMessage(
            EventIngestMessage.CURRENT_SCHEMA_VERSION,
            customer.organizationId(),
            customer.environmentId(),
            transactionId,
            customer.customerId(),
            type,
            Map.of(),
            occurredAt,
            acceptedAt,
            UUID.randomUUID(),
            "api_key",
            UUID.randomUUID());
    return new EventMessageInsertion(message, properties);
  }

  private static Map<String, Object> valueless(String property) {
    Map<String, Object> values = new HashMap<>();
    values.put(property, null);
    return values;
  }
}
