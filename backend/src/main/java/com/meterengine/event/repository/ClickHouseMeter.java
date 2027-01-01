package com.meterengine.event.repository;

import com.meterengine.event.api.EventMeter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

// 이벤트 한 줄을 과금 미터 하나와 맞춰 보는 ClickHouse 식을 만든다. position은 매개변수 배열에서 미터의 자리로, 1부터 센다.
// 미터 배열을 람다로 돌면 ClickHouse가 property_texts를 미터 수만큼 복사한다. 미터마다 식을 펼치면 157만 건에서 3.1초가 0.5초로 준다.
record ClickHouseMeter(EventMeter meter, int position) {

  private static final String COUNT = "count";
  private static final String COUNT_DISTINCT = "count_distinct";
  private static final String NEVER = "false";

  static List<ClickHouseMeter> of(List<EventMeter> meters) {
    List<ClickHouseMeter> numbered = new ArrayList<>();
    for (EventMeter meter : meters) {
      numbered.add(new ClickHouseMeter(meter, numbered.size() + 1));
    }
    return numbered;
  }

  // 식이 가리키는 배열이다. 식을 만든 목록과 같은 목록을 준다.
  static Map<String, Object> parametersOf(List<EventMeter> meters) {
    return Map.of(
        "meter_codes", valuesOf(meters, EventMeter::code),
        "meter_event_types", valuesOf(meters, EventMeter::eventType),
        "meter_properties", valuesOf(meters, ClickHouseMeter::propertyOf),
        "meter_dimensions", valuesOf(meters, EventMeter::dimensionProperties));
  }

  static boolean readsProperty(EventMeter meter) {
    return !COUNT.equals(meter.aggregation());
  }

  static boolean readsNumber(EventMeter meter) {
    return readsProperty(meter) && !COUNT_DISTINCT.equals(meter.aggregation());
  }

  String code() {
    return "{meter_codes:Array(String)}[%d]".formatted(position);
  }

  String countsType() {
    return "type = {meter_event_types:Array(String)}[%d]".formatted(position);
  }

  // property_texts는 큰 열이라 고유 수를 세는 미터만 읽는다. 고유 수는 숫자와 글자와 참거짓을 센다. 없는 속성의 글자는 빈 글자다.
  String cannotRead() {
    if (!readsProperty(meter)) {
      return NEVER;
    }
    String isNumber =
        "has(decimal_properties, %1$s) OR has(oversized_number_properties, %1$s)"
            .formatted(property());
    if (readsNumber(meter)) {
      return "NOT (%s)".formatted(isNumber);
    }
    return "NOT (%1$s OR startsWith(%2$s, '\"') OR %2$s IN ('true', 'false'))"
        .formatted(isNumber, textOf(property()));
  }

  // 넣을 때 숫자를 지수 없이 쓰고 -0은 0으로 쓴다. 빼기로 시작하는 JSON 값은 0보다 작은 숫자뿐이다.
  String isNegative() {
    return readsNumber(meter) ? "startsWith(%s, '-')".formatted(textOf(property())) : NEVER;
  }

  // 숫자는 십진수로 바꾼 글자를 써서 1과 1.0이 같은 값이 된다. 사용량을 조합으로 묶는 식(ClickHouseMetricUsageStore)과 같다.
  List<String> dimensionKeys() {
    List<String> keys = new ArrayList<>();
    for (int index = 1; index <= meter.dimensionProperties().size(); index++) {
      String name = "{meter_dimensions:Array(Array(String))}[%d][%d]".formatted(position, index);
      keys.add(
          "if(has(decimal_properties, %1$s), ifNull(toString(toDecimal256OrNull(%2$s, 30)), %2$s), if(%2$s = '', 'null', %2$s))"
              .formatted(name, textOf(name)));
    }
    return keys;
  }

  private String property() {
    return "{meter_properties:Array(String)}[%d]".formatted(position);
  }

  private static String textOf(String name) {
    return "property_texts[%s]".formatted(name);
  }

  private static String propertyOf(EventMeter meter) {
    return meter.targetProperty() == null ? "" : meter.targetProperty();
  }

  private static <T> List<T> valuesOf(List<EventMeter> meters, Function<EventMeter, T> value) {
    return meters.stream().map(value).toList();
  }
}
