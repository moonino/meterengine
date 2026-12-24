package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TopLevelPropertiesTest {

  private static final String THIRTY_FRACTION_DIGITS = "0.123456789012345678901234567890";
  private static final String THIRTY_ONE_FRACTION_DIGITS = "0.1234567890123456789012345678901";
  private static final String THIRTY_SEVEN_INTEGER_DIGITS = "1234567890123456789012345678901234567";
  private static final String THIRTY_EIGHT_INTEGER_DIGITS =
      "12345678901234567890123456789012345678";

  @Test
  void 숫자는_자릿수_그대로_글자로_담는다() {
    TopLevelProperties properties =
        TopLevelProperties.of(
            "{\"small\": 0.1234567890123456789, \"large\": 123456789012345678901234567890}");

    assertThat(properties.textByName())
        .containsEntry("small", "0.1234567890123456789")
        .containsEntry("large", "123456789012345678901234567890");
  }

  // 합의 소수 자릿수는 가장 긴 값을 따른다. 끝의 0을 지우면 그 자릿수가 달라진다.
  @Test
  void 숫자_끝의_0을_지우지_않는다() {
    TopLevelProperties properties = TopLevelProperties.of("{\"tokens\": 1.50}");

    assertThat(properties.textByName()).containsEntry("tokens", "1.50");
  }

  // PostgreSQL의 jsonb도 지수를 풀어서 둔다.
  @Test
  void 지수로_적힌_숫자는_풀어서_담는다() {
    TopLevelProperties properties =
        TopLevelProperties.of("{\"thousand\": 1e3, \"fifteen\": 1.50e1, \"tiny\": 1E-3}");

    assertThat(properties.textByName())
        .containsEntry("thousand", "1000")
        .containsEntry("fifteen", "15.0")
        .containsEntry("tiny", "0.001");
  }

  @Test
  void 십진수에_담기는_숫자의_이름을_낸다() {
    TopLevelProperties properties =
        TopLevelProperties.of("{\"tokens\": 10, \"model\": \"opus\", \"cached\": true}");

    assertThat(properties.decimalNames()).containsExactly("tokens");
    assertThat(properties.oversizedNumberNames()).isEmpty();
  }

  @Test
  void 소수_30자리까지는_십진수에_담기고_31자리부터는_담기지_않는다() {
    TopLevelProperties properties =
        TopLevelProperties.of(
            "{\"fits\": %s, \"oversized\": %s}"
                .formatted(THIRTY_FRACTION_DIGITS, THIRTY_ONE_FRACTION_DIGITS));

    assertThat(properties.decimalNames()).containsExactly("fits");
    assertThat(properties.oversizedNumberNames()).containsExactly("oversized");
  }

  @Test
  void 정수부_37자리까지는_십진수에_담기고_38자리부터는_담기지_않는다() {
    TopLevelProperties properties =
        TopLevelProperties.of(
            "{\"fits\": %s, \"oversized\": -%s}"
                .formatted(THIRTY_SEVEN_INTEGER_DIGITS, THIRTY_EIGHT_INTEGER_DIGITS));

    assertThat(properties.decimalNames()).containsExactly("fits");
    assertThat(properties.oversizedNumberNames()).containsExactly("oversized");
  }

  @Test
  void 지수를_풀면_정수부가_길어지는_숫자도_담기지_않는다() {
    TopLevelProperties properties = TopLevelProperties.of("{\"huge\": 1e37}");

    assertThat(properties.oversizedNumberNames()).containsExactly("huge");
  }

  @Test
  void 담기지_않는_숫자도_글자는_담는다() {
    TopLevelProperties properties =
        TopLevelProperties.of("{\"oversized\": %s}".formatted(THIRTY_ONE_FRACTION_DIGITS));

    assertThat(properties.textByName()).containsEntry("oversized", THIRTY_ONE_FRACTION_DIGITS);
  }

  @Test
  void 숫자가_아닌_값은_JSON_글자로_담는다() {
    TopLevelProperties properties =
        TopLevelProperties.of("{\"model\": \"opus\", \"cached\": true, \"region\": null}");

    assertThat(properties.textByName())
        .containsEntry("model", "\"opus\"")
        .containsEntry("cached", "true")
        .containsEntry("region", "null");
  }

  // 같은 객체가 이중 쓰기와 옮기기에서 키 순서만 다르게 들어온다. 순서가 다르면 다른 조합으로 묶인다.
  @Test
  void 안쪽_객체는_키를_정렬한_글자로_담는다() {
    TopLevelProperties properties =
        TopLevelProperties.of("{\"labels\": {\"zone\": \"b\", \"app\": \"a\"}}");

    assertThat(properties.textByName()).containsEntry("labels", "{\"app\":\"a\",\"zone\":\"b\"}");
  }

  // 이중 쓰기는 Java가 쓴 글자를, 옮기기는 PostgreSQL이 지수를 푼 글자를 넣는다. 둘이 같은 글자가 되어야 한다.
  @Test
  void 안쪽_객체의_숫자도_지수_없이_자릿수_그대로_쓴다() {
    TopLevelProperties properties =
        TopLevelProperties.of("{\"usage\": {\"thousand\": 1e3, \"price\": 0.2500}}");

    assertThat(properties.textByName())
        .containsEntry("usage", "{\"price\":0.2500,\"thousand\":1000}");
  }

  @Test
  void 안쪽_객체의_숫자는_이름에_넣지_않는다() {
    TopLevelProperties properties = TopLevelProperties.of("{\"usage\": {\"tokens\": 9}}");

    assertThat(properties.decimalNames()).isEmpty();
    assertThat(properties.oversizedNumberNames()).isEmpty();
  }

  @Test
  void 속성이_객체가_아니면_아무것도_꺼내지_않는다() {
    TopLevelProperties properties = TopLevelProperties.of("null");

    assertThat(properties.textByName()).isEmpty();
    assertThat(properties.decimalNames()).isEmpty();
    assertThat(properties.oversizedNumberNames()).isEmpty();
  }
}
