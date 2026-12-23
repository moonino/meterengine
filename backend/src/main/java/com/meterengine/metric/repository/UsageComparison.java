package com.meterengine.metric.repository;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.DimensionUsage;
import com.meterengine.metric.dto.UsageDifference;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

// 두 곳에서 낸 집계를 줄(고객 전체, 고객의 속성 값 조합) 단위로 견준다.
// 값은 십진수 글자로 견준다. 값이 같아도 소수 자릿수가 다르면 단위로 나눈 결과가 달라질 수 있다.
public final class UsageComparison {

  public static final String CUSTOMER_TOTAL = "(고객 전체)";
  public static final String ABSENT = "(없음)";
  private static final String SAME_LINE_SEPARATOR = " + ";

  private UsageComparison() {}

  public static List<UsageDifference> differences(
      AggregatedQuantities primary, AggregatedQuantities shadow) {
    Map<Line, String> primaryLines = lines(primary);
    Map<Line, String> shadowLines = lines(shadow);
    TreeSet<Line> everyLine = new TreeSet<>(primaryLines.keySet());
    everyLine.addAll(shadowLines.keySet());
    return everyLine.stream()
        .filter(
            line ->
                !primaryLines
                    .getOrDefault(line, ABSENT)
                    .equals(shadowLines.getOrDefault(line, ABSENT)))
        .map(
            line ->
                new UsageDifference(
                    line.customerId(),
                    line.dimensionValues(),
                    primaryLines.getOrDefault(line, ABSENT),
                    shadowLines.getOrDefault(line, ABSENT)))
        .toList();
  }

  private record Line(UUID customerId, String dimensionValues) implements Comparable<Line> {
    @Override
    public int compareTo(Line other) {
      int byCustomer = customerId.compareTo(other.customerId);
      return byCustomer != 0 ? byCustomer : dimensionValues.compareTo(other.dimensionValues);
    }
  }

  private record LineQuantities(Line line, String quantities) {}

  // 한쪽이 같은 조합을 여러 줄로 내면 그대로 이어 붙인다. 다른 쪽의 한 줄과 달라 다른 줄로 잡힌다.
  private static Map<Line, String> lines(AggregatedQuantities quantities) {
    List<LineQuantities> lines = new ArrayList<>();
    quantities
        .totalByCustomerId()
        .forEach((customerId, usage) -> lines.add(lineOf(customerId, CUSTOMER_TOTAL, usage)));
    quantities
        .dimensionUsagesByCustomerId()
        .forEach(
            (customerId, usages) ->
                usages.forEach(
                    usage ->
                        lines.add(
                            lineOf(customerId, combination(usage.dimensionValues()), usage))));
    return lines.stream()
        .collect(
            Collectors.groupingBy(
                LineQuantities::line,
                Collectors.mapping(
                    LineQuantities::quantities,
                    Collectors.collectingAndThen(
                        Collectors.toList(),
                        sameLine ->
                            sameLine.stream()
                                .sorted()
                                .collect(Collectors.joining(SAME_LINE_SEPARATOR))))));
  }

  private static LineQuantities lineOf(
      UUID customerId, String dimensionValues, DimensionUsage usage) {
    return new LineQuantities(new Line(customerId, dimensionValues), quantitiesOf(usage));
  }

  private static String quantitiesOf(DimensionUsage usage) {
    return "%s (원본 %s, 분자 %s, 분모 %s)"
        .formatted(
            usage.quantity().toPlainString(),
            usage.rawQuantity().toPlainString(),
            usage.rawQuantityNumerator().toPlainString(),
            usage.rawQuantityDenominator().toPlainString());
  }

  private static String combination(Map<String, Object> dimensionValues) {
    return new TreeMap<>(dimensionValues)
        .entrySet().stream()
            .map(entry -> entry.getKey() + "=" + comparable(entry.getValue()))
            .collect(Collectors.joining(", "));
  }

  // 두 저장소가 같은 숫자를 다른 모양(1과 1.0)으로 돌려줄 수 있어 숫자는 값으로 견준다. 글자는 따옴표로 숫자와 가른다.
  private static String comparable(Object dimensionValue) {
    return switch (dimensionValue) {
      case Number number -> new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
      case String text -> "\"" + text + "\"";
      case null -> "null";
      default -> dimensionValue.toString();
    };
  }
}
