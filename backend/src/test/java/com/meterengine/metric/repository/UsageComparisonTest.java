package com.meterengine.metric.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.DimensionUsage;
import com.meterengine.metric.dto.UsageDifference;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UsageComparisonTest {

  private static final UUID CUSTOMER = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID ANOTHER_CUSTOMER =
      UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final Map<String, Object> OPUS = Map.of("model", "opus");

  @Test
  void 같은_집계는_다른_줄이_없다() {
    AggregatedQuantities primary = quantities(total(CUSTOMER, "30"), line(CUSTOMER, OPUS, "30"));
    AggregatedQuantities shadow = quantities(total(CUSTOMER, "30"), line(CUSTOMER, OPUS, "30"));

    assertThat(UsageComparison.differences(primary, shadow)).isEmpty();
  }

  @Test
  void 고객_전체의_값이_다르면_그_줄을_낸다() {
    AggregatedQuantities primary = quantities(total(CUSTOMER, "30"));
    AggregatedQuantities shadow = quantities(total(CUSTOMER, "31"));

    List<UsageDifference> differences = UsageComparison.differences(primary, shadow);

    assertThat(differences)
        .singleElement()
        .satisfies(
            difference -> {
              assertThat(difference.customerId()).isEqualTo(CUSTOMER);
              assertThat(difference.dimensionValues()).isEqualTo(UsageComparison.CUSTOMER_TOTAL);
              assertThat(difference.primaryQuantities()).contains("30");
              assertThat(difference.shadowQuantities()).contains("31");
            });
  }

  @Test
  void 조합의_값이_다르면_그_조합을_낸다() {
    AggregatedQuantities primary = quantities(total(CUSTOMER, "30"), line(CUSTOMER, OPUS, "30"));
    AggregatedQuantities shadow = quantities(total(CUSTOMER, "30"), line(CUSTOMER, OPUS, "29"));

    assertThat(UsageComparison.differences(primary, shadow))
        .extracting(UsageDifference::dimensionValues)
        .containsExactly("model=\"opus\"");
  }

  @Test
  void 그림자에만_없는_고객은_없음으로_낸다() {
    AggregatedQuantities primary = quantities(total(CUSTOMER, "30"), total(ANOTHER_CUSTOMER, "5"));
    AggregatedQuantities shadow = quantities(total(CUSTOMER, "30"));

    assertThat(UsageComparison.differences(primary, shadow))
        .singleElement()
        .satisfies(
            difference -> {
              assertThat(difference.customerId()).isEqualTo(ANOTHER_CUSTOMER);
              assertThat(difference.shadowQuantities()).isEqualTo(UsageComparison.ABSENT);
            });
  }

  @Test
  void 그림자에만_있는_고객은_원래_쪽을_없음으로_낸다() {
    AggregatedQuantities primary = quantities(total(CUSTOMER, "30"));
    AggregatedQuantities shadow = quantities(total(CUSTOMER, "30"), total(ANOTHER_CUSTOMER, "5"));

    assertThat(UsageComparison.differences(primary, shadow))
        .singleElement()
        .extracting(UsageDifference::primaryQuantities)
        .isEqualTo(UsageComparison.ABSENT);
  }

  // 단위로 나눌 때 원본의 소수 자릿수를 쓴다. 값이 같아도 자릿수가 다르면 나눈 결과가 달라질 수 있다.
  @Test
  void 값이_같아도_소수_자릿수가_다르면_다른_줄이다() {
    AggregatedQuantities primary = quantities(total(CUSTOMER, "4.00"));
    AggregatedQuantities shadow = quantities(total(CUSTOMER, "4"));

    assertThat(UsageComparison.differences(primary, shadow)).hasSize(1);
  }

  @Test
  void 값이_같아도_분자와_분모가_다르면_다른_줄이다() {
    AggregatedQuantities primary = quantities(fraction(CUSTOMER, "2", "4", "2"));
    AggregatedQuantities shadow = quantities(fraction(CUSTOMER, "2", "2", "1"));

    assertThat(UsageComparison.differences(primary, shadow)).hasSize(1);
  }

  // 두 저장소가 같은 숫자를 다른 모양(1과 1.0)으로 돌려줄 수 있다. 같은 조합으로 묶인 것이라 같은 줄로 본다.
  @Test
  void 숫자인_속성_값은_적힌_모양이_달라도_같은_조합이다() {
    AggregatedQuantities primary = quantities(line(CUSTOMER, Map.of("region", 1), "30"));
    AggregatedQuantities shadow = quantities(line(CUSTOMER, Map.of("region", 1.0), "30"));

    assertThat(UsageComparison.differences(primary, shadow)).isEmpty();
  }

  @Test
  void 글자인_속성_값과_숫자인_속성_값은_다른_조합이다() {
    AggregatedQuantities primary = quantities(line(CUSTOMER, Map.of("region", "1"), "30"));
    AggregatedQuantities shadow = quantities(line(CUSTOMER, Map.of("region", 1), "30"));

    assertThat(UsageComparison.differences(primary, shadow)).hasSize(2);
  }

  @Test
  void 값이_없는_속성_값도_같은_조합으로_견준다() {
    AggregatedQuantities primary = quantities(line(CUSTOMER, valueless("region"), "30"));
    AggregatedQuantities shadow = quantities(line(CUSTOMER, valueless("region"), "30"));

    assertThat(UsageComparison.differences(primary, shadow)).isEmpty();
  }

  @Test
  void 속성의_차례가_달라도_같은_조합이다() {
    Map<String, Object> modelFirst = new LinkedHashMap<>();
    modelFirst.put("model", "opus");
    modelFirst.put("region", "kr");
    Map<String, Object> regionFirst = new LinkedHashMap<>();
    regionFirst.put("region", "kr");
    regionFirst.put("model", "opus");
    AggregatedQuantities primary = quantities(line(CUSTOMER, modelFirst, "30"));
    AggregatedQuantities shadow = quantities(line(CUSTOMER, regionFirst, "30"));

    assertThat(UsageComparison.differences(primary, shadow)).isEmpty();
  }

  // 쪼개진 줄 가운데 하나가 다른 쪽과 같더라도 나머지 줄을 흘리지 않는다.
  @Test
  void 한쪽이_같은_조합을_두_줄로_내면_다른_줄이다() {
    AggregatedQuantities primary = quantities(line(CUSTOMER, Map.of("region", 1), "30"));
    AggregatedQuantities shadow =
        quantities(
            line(CUSTOMER, Map.of("region", 1), "30"), line(CUSTOMER, Map.of("region", 1.0), "5"));

    assertThat(UsageComparison.differences(primary, shadow)).hasSize(1);
  }

  private record GivenLine(UUID customerId, boolean total, DimensionUsage usage) {}

  private static GivenLine total(UUID customerId, String quantity) {
    return new GivenLine(customerId, true, new DimensionUsage(Map.of(), new BigDecimal(quantity)));
  }

  private static GivenLine fraction(
      UUID customerId, String quantity, String numerator, String denominator) {
    BigDecimal value = new BigDecimal(quantity);
    return new GivenLine(
        customerId,
        true,
        new DimensionUsage(
            Map.of(), value, value, new BigDecimal(numerator), new BigDecimal(denominator)));
  }

  private static GivenLine line(
      UUID customerId, Map<String, Object> dimensionValues, String quantity) {
    return new GivenLine(
        customerId, false, new DimensionUsage(dimensionValues, new BigDecimal(quantity)));
  }

  private static AggregatedQuantities quantities(GivenLine... lines) {
    Map<UUID, DimensionUsage> totals = new HashMap<>();
    Map<UUID, List<DimensionUsage>> dimensionUsages = new HashMap<>();
    for (GivenLine line : lines) {
      if (line.total()) totals.put(line.customerId(), line.usage());
      else
        dimensionUsages
            .computeIfAbsent(line.customerId(), ignored -> new ArrayList<>())
            .add(line.usage());
    }
    return new AggregatedQuantities(totals, dimensionUsages);
  }

  private static Map<String, Object> valueless(String property) {
    Map<String, Object> values = new HashMap<>();
    values.put(property, null);
    return values;
  }
}
