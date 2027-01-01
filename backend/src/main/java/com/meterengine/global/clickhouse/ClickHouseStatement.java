package com.meterengine.global.clickhouse;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// ClickHouse는 128KiB(http_max_field_value_size)가 넘는 매개변수 하나를 거절한다.
// 긴 목록은 여러 매개변수로 나눠 보내고, 목록이 있던 자리에서 다시 잇는다.
record ClickHouseStatement(String sql, Map<String, Object> valueByParameterName) {

  // 특수문자는 두 글자로 늘어나므로 절반까지만 채운다.
  private static final int MAX_PART_BYTES = 60_000;
  // 원소마다 붙는 따옴표 둘과 쉼표다.
  private static final int ELEMENT_OVERHEAD_BYTES = 3;

  static ClickHouseStatement of(String sql, Map<String, Object> valueByParameterName) {
    String splitSql = sql;
    Map<String, Object> splitValues = new HashMap<>();
    for (Map.Entry<String, Object> parameter : valueByParameterName.entrySet()) {
      List<List<Object>> parts = partsOf(parameter.getValue());
      if (parts.size() <= 1) {
        splitValues.put(parameter.getKey(), parameter.getValue());
        continue;
      }
      for (int index = 0; index < parts.size(); index++) {
        splitValues.put(partName(parameter.getKey(), index), parts.get(index));
      }
      splitSql = joinParts(splitSql, parameter.getKey(), parts.size());
    }
    return new ClickHouseStatement(splitSql, splitValues);
  }

  private static List<List<Object>> partsOf(Object value) {
    if (!(value instanceof List<?> elements)) {
      return List.of();
    }
    List<List<Object>> parts = new ArrayList<>();
    int partBytes = MAX_PART_BYTES;
    for (Object element : elements) {
      int elementBytes = byteLength(element);
      if (partBytes + elementBytes > MAX_PART_BYTES) {
        parts.add(new ArrayList<>());
        partBytes = 0;
      }
      parts.getLast().add(element);
      partBytes += elementBytes;
    }
    return parts;
  }

  private static int byteLength(Object element) {
    return element.toString().getBytes(StandardCharsets.UTF_8).length + ELEMENT_OVERHEAD_BYTES;
  }

  // {ids:Array(UUID)} -> arrayConcat({ids_part0:Array(UUID)}, {ids_part1:Array(UUID)})
  private static String joinParts(String sql, String name, int partCount) {
    Pattern placeholder = Pattern.compile("\\{" + Pattern.quote(name) + ":([^}]+)}");
    return placeholder
        .matcher(sql)
        .replaceAll(
            found -> {
              List<String> parts = new ArrayList<>();
              for (int index = 0; index < partCount; index++) {
                parts.add("{" + partName(name, index) + ":" + found.group(1) + "}");
              }
              return Matcher.quoteReplacement("arrayConcat(" + String.join(", ", parts) + ")");
            });
  }

  private static String partName(String name, int index) {
    return name + "_part" + index;
  }
}
