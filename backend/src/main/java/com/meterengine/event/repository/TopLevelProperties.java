package com.meterengine.event.repository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

// ClickHouse의 JSON 함수는 숫자를 실수로 거쳐 자릿수가 바뀐다. 집계가 읽을 값을 넣을 때 여기서 꺼내 둔다.
// textByName은 최상위 속성마다 값의 JSON 글자다. 숫자는 지수 없이 자릿수 그대로 쓴다.
record TopLevelProperties(
    Map<String, String> textByName, List<String> decimalNames, List<String> oversizedNumberNames) {

  // ClickHouse에서 계산에 쓰는 Decimal(76, 30)의 자릿수다. event.sql의 주석과 같아야 한다.
  private static final int DECIMAL_PRECISION = 76;
  private static final int DECIMAL_SCALE = 30;
  // ClickHouse는 십진수의 합이 76자리를 넘어도 오류 없이 틀린 값을 낸다. 10억 건을 더해도 넘지 않게 자리를 남긴다.
  private static final int SUM_HEADROOM_DIGITS = 9;
  private static final int MAX_INTEGER_DIGITS =
      DECIMAL_PRECISION - DECIMAL_SCALE - SUM_HEADROOM_DIGITS;

  private static final JsonMapper EXACT_NUMBER_MAPPER =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(JsonNodeFeature.WRITE_PROPERTIES_SORTED)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  static TopLevelProperties of(String propertiesJson) {
    Map<String, String> textByName = new LinkedHashMap<>();
    List<String> decimalNames = new ArrayList<>();
    List<String> oversizedNumberNames = new ArrayList<>();
    for (Map.Entry<String, JsonNode> property :
        EXACT_NUMBER_MAPPER.readTree(propertiesJson).properties()) {
      JsonNode value = property.getValue();
      if (!value.isNumber()) {
        textByName.put(property.getKey(), EXACT_NUMBER_MAPPER.writeValueAsString(value));
        continue;
      }
      BigDecimal number = value.decimalValue();
      textByName.put(property.getKey(), number.toPlainString());
      (fitsDecimal(number) ? decimalNames : oversizedNumberNames).add(property.getKey());
    }
    return new TopLevelProperties(
        Map.copyOf(textByName), List.copyOf(decimalNames), List.copyOf(oversizedNumberNames));
  }

  private static boolean fitsDecimal(BigDecimal number) {
    int integerDigits = number.precision() - number.scale();
    return number.scale() <= DECIMAL_SCALE && integerDigits <= MAX_INTEGER_DIGITS;
  }
}
