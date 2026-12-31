package com.meterengine.event.repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 속성이 조건 JSON을 품는지 묻는 ClickHouse 식을 만든다. PostgreSQL의 jsonb @>와 같은 규칙이다.
// 최상위 값은 넣을 때 꺼내 둔 글자(property_texts)로 정확히 비교한다. 안쪽 숫자는 ClickHouse가 실수로 읽어 17자리까지만 정확하다.
final class ClickHousePropertyCondition {

  private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
  private static final String ALWAYS = "1";
  // 숫자 글자에서 소수부 끝의 0을 지워 1과 1.0을 같은 값으로 본다.
  private static final String WITHOUT_TRAILING_ZEROS =
      "if(position(%1$s, '.') = 0, %1$s, replaceRegexpOne(%1$s, '\\\\.?0+$', ''))";

  private final Map<String, Object> valueByParameterName = new LinkedHashMap<>();
  private final String sql;
  private int elementDepth;

  private ClickHousePropertyCondition(String conditionJson) {
    this.sql = topLevel(conditionJson);
  }

  static ClickHousePropertyCondition of(String conditionJson) {
    return new ClickHousePropertyCondition(conditionJson);
  }

  String sql() {
    return sql;
  }

  Map<String, Object> valueByParameterName() {
    return Map.copyOf(valueByParameterName);
  }

  private String topLevel(String conditionJson) {
    Map<String, String> textByName = TopLevelProperties.of(conditionJson).textByName();
    List<String> conditions = new ArrayList<>();
    for (Map.Entry<String, JsonNode> property : JSON_MAPPER.readTree(conditionJson).properties()) {
      String stored = "property_texts[%s]".formatted(parameter("String", property.getKey()));
      JsonNode expected = property.getValue();
      String expectedText = textByName.get(property.getKey());
      if (expected.isContainer()) {
        conditions.add(contains(stored, expected));
      } else if (expected.isNumber()) {
        conditions.add(
            "%s = %s"
                .formatted(
                    WITHOUT_TRAILING_ZEROS.formatted(stored),
                    WITHOUT_TRAILING_ZEROS.formatted(parameter("String", expectedText))));
      } else {
        conditions.add("%s = %s".formatted(stored, parameter("String", expectedText)));
      }
    }
    return allOf(conditions);
  }

  private String contains(String stored, JsonNode expected) {
    if (expected.isObject()) {
      return containsObject(stored, expected);
    }
    if (expected.isArray()) {
      return containsArray(stored, expected);
    }
    if (expected.isNumber()) {
      return "(JSONType(%1$s) IN ('Int64', 'UInt64', 'Double') AND JSONExtractFloat(%1$s) = %2$s)"
          .formatted(stored, parameter("Float64", expected.doubleValue()));
    }
    if (expected.isString()) {
      return "(JSONType(%1$s) = 'String' AND JSONExtractString(%1$s) = %2$s)"
          .formatted(stored, parameter("String", expected.stringValue()));
    }
    return "%s = %s".formatted(stored, parameter("String", expected.toString()));
  }

  private String containsObject(String stored, JsonNode expected) {
    List<String> conditions = new ArrayList<>();
    conditions.add("JSONType(%s) = 'Object'".formatted(stored));
    for (Map.Entry<String, JsonNode> property : expected.properties()) {
      String name = parameter("String", property.getKey());
      conditions.add(
          contains("JSONExtractRaw(%s, %s)".formatted(stored, name), property.getValue()));
    }
    return allOf(conditions);
  }

  // 배열은 순서와 개수를 보지 않는다. 조건의 원소마다 그것을 품는 원소가 하나라도 있으면 된다.
  private String containsArray(String stored, JsonNode expected) {
    List<String> conditions = new ArrayList<>();
    conditions.add("JSONType(%s) = 'Array'".formatted(stored));
    String element = "element_" + elementDepth++;
    for (JsonNode expectedElement : expected) {
      conditions.add(
          "arrayExists(%s -> %s, JSONExtractArrayRaw(%s))"
              .formatted(element, contains(element, expectedElement), stored));
    }
    elementDepth--;
    return allOf(conditions);
  }

  private String parameter(String type, Object value) {
    String name = "property_" + valueByParameterName.size();
    valueByParameterName.put(name, value);
    return "{%s:%s}".formatted(name, type);
  }

  private static String allOf(List<String> conditions) {
    return conditions.isEmpty() ? ALWAYS : "(" + String.join(" AND ", conditions) + ")";
  }
}
