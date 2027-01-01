package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.api.UsagePriceDiagnostics.UnpricedGroup;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventIssueResponse;
import com.meterengine.event.dto.EventIssuesResponse.Summary;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.repository.EventIssueStore.IssuePage;
import com.meterengine.event.repository.EventIssueStore.IssueQuery;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

// 문제 있는 이벤트를 찾는 저장소의 구현이 모두 지켜야 하는 동작이다. 구현마다 이 시험을 물려받아 돌린다.
// 과금 미터와 고객과 인보이스는 어느 구현이든 PostgreSQL에 있다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
abstract class EventIssueStoreContractTest {

  private static final YearMonth MONTH = YearMonth.of(2026, 12);
  private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-01T00:00:00+09:00");
  private static final OffsetDateTime CUTOFF = OffsetDateTime.parse("2026-12-20T00:00:00+09:00");
  private static final OffsetDateTime IN_RANGE = OffsetDateTime.parse("2026-12-10T12:00:00+09:00");
  private static final Instant ACCEPTED_AT = Instant.parse("2026-12-10T03:00:01.654321Z");
  private static final String CHAT = "chat";
  private static final String UNKNOWN = "unknown_event_type";
  private static final String INVALID = "invalid_target_property";
  private static final String UNPRICED = "unpriced_usage";
  private static final List<UnpricedGroup> ALL_PRICED = List.of();

  @Autowired protected JdbcTemplate jdbcTemplate;
  @Autowired protected JsonMapper jsonMapper;

  private UUID organizationId;
  private UUID customerId;

  protected abstract EventStore eventStore();

  protected abstract EventIssueStore eventIssueStore();

  @BeforeEach
  void createOrganization() {
    organizationId =
        jdbcTemplate.queryForObject(
            "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
    customerId = customer("아크메", "acme-1");
  }

  @Test
  void 문제_행에_이벤트와_고객과_미터를_담는다() {
    meter("chat-tokens", CHAT, "sum", "tokens");
    store("tx-1", customerId, CHAT, "{\"tokens\":\"bad\"}", IN_RANGE);

    EventIssueResponse issue = search(ALL_PRICED).issues().getFirst();

    assertThat(issue.transactionId()).isEqualTo("tx-1");
    assertThat(issue.customerId()).isEqualTo(customerId);
    assertThat(issue.customerName()).isEqualTo("아크메");
    assertThat(issue.type()).isEqualTo(CHAT);
    assertThat(issue.occurredAt().toInstant()).isEqualTo(IN_RANGE.toInstant());
    assertThat(issue.receivedAt().toInstant()).isEqualTo(ACCEPTED_AT);
    assertThat(issue.reason()).isEqualTo(INVALID);
    assertThat(issue.billableMetricCode()).isEqualTo("chat-tokens");
    assertThat(issue.targetProperty()).isEqualTo("tokens");
    assertThat(issue.actionHint()).contains("수량 속성");
    assertThat(issue.negativeQuantity()).isFalse();
  }

  @Test
  void 미터가_없는_종류는_미터와_속성이_비어_있다() {
    store("tx-1", customerId, "image", "{}", IN_RANGE);

    EventIssueResponse issue = search(ALL_PRICED).issues().getFirst();

    assertThat(issue.reason()).isEqualTo(UNKNOWN);
    assertThat(issue.billableMetricCode()).isNull();
    assertThat(issue.targetProperty()).isNull();
  }

  @Test
  void 건수_미터는_단가가_없을_때만_문제이고_속성이_비어_있다() {
    meter("chat-count", CHAT, "count", null);
    store("tx-1", customerId, CHAT, "{}", IN_RANGE);

    assertThat(search(ALL_PRICED).issues()).isEmpty();
    EventIssueResponse issue = search(List.of(unpriced("chat-count", "{}"))).issues().getFirst();
    assertThat(issue.reason()).isEqualTo(UNPRICED);
    assertThat(issue.targetProperty()).isNull();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "sum            | {\"value\":3}       | 0",
        "sum            | {\"value\":1e60}    | 0",
        "sum            | {\"value\":\"3\"}   | 1",
        "sum            | {}                  | 1",
        "count_distinct | {\"value\":\"3\"}   | 0",
        "count_distinct | {\"value\":false}   | 0",
        "count_distinct | {\"value\":null}    | 1",
        "count_distinct | {\"value\":[1]}     | 1",
      })
  void 집계가_읽지_못하는_값만_문제다(String aggregation, String properties, long invalid) {
    meter("chat-value", CHAT, aggregation, "value");
    store("tx-1", customerId, CHAT, properties, IN_RANGE);

    assertThat(search(ALL_PRICED).summary()).isEqualTo(new Summary(0, invalid, 0));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"model\":\"a\"}         | {\"model\":\"a\"}      | 1",
        "{\"model\":\"a\"}         | {\"model\":\"b\"}      | 0",
        "{\"model\":\"a\"}         | {\"model\":\"A\"}      | 0",
        "{\"model\":1.0}           | {\"model\":1}          | 1",
        "{\"model\":1}             | {\"model\":1.0}        | 1",
        "{\"model\":100}           | {\"model\":1e2}        | 1",
        "{\"model\":0.10}          | {\"model\":0.1}        | 1",
        "{\"model\":-0.0}          | {\"model\":0}          | 1",
        "{\"model\":1}             | {\"model\":\"1\"}      | 0",
        "{\"model\":true}          | {\"model\":true}       | 1",
        "{\"model\":null}          | {\"model\":null}       | 1",
        "{}                        | {\"model\":null}       | 1",
        "{\"model\":\"null\"}      | {\"model\":null}       | 0",
        "{\"model\":\"한\\n\\\"글\"} | {\"model\":\"한\\n\\\"글\"} | 1",
      })
  void 단가_없는_조합과_값이_같은_이벤트만_찾는다(String properties, String dimensionValues, long unpriced) {
    meter("chat-count", CHAT, "count", null, "{model}");
    store("tx-1", customerId, CHAT, properties, IN_RANGE);

    assertThat(search(List.of(unpriced("chat-count", dimensionValues))).summary().unpricedUsage())
        .isEqualTo(unpriced);
  }

  @Test
  void 차원이_둘이면_둘_다_같아야_한다() {
    meter("chat-count", CHAT, "count", null, "{model,region}");
    store("same", customerId, CHAT, "{\"region\":\"kr\",\"model\":\"a\"}", IN_RANGE);
    store("swapped", customerId, CHAT, "{\"region\":\"a\",\"model\":\"kr\"}", IN_RANGE);
    store("half", customerId, CHAT, "{\"model\":\"a\"}", IN_RANGE);

    assertThat(
            transactionIds(
                search(List.of(unpriced("chat-count", "{\"model\":\"a\",\"region\":\"kr\"}")))))
        .containsExactly("same");
  }

  @Test
  void 단가_없는_조합은_그_고객과_그_미터에만_걸린다() {
    UUID other = customer("베타", null);
    meter("a-count", CHAT, "count", null);
    meter("b-count", CHAT, "count", null);
    store("tx-1", customerId, CHAT, "{}", IN_RANGE);
    store("tx-2", other, CHAT, "{}", IN_RANGE);

    IssuePage found = search(List.of(unpriced("b-count", "{}")));

    assertThat(transactionIds(found)).containsExactly("tx-1");
    assertThat(found.issues().getFirst().billableMetricCode()).isEqualTo("b-count");
  }

  @Test
  void 수량을_못_읽으면_단가가_없어도_수량_문제로만_본다() {
    meter("chat-tokens", CHAT, "sum", "tokens");
    store("tx-1", customerId, CHAT, "{\"tokens\":\"bad\"}", IN_RANGE);

    assertThat(search(List.of(unpriced("chat-tokens", "{}"))).summary())
        .isEqualTo(new Summary(0, 1, 0));
  }

  @ParameterizedTest
  @CsvSource({"sum, true", "count, false", "count_distinct, false"})
  void 숫자를_집계하는_미터만_음수를_표시한다(String aggregation, boolean negative) {
    meter("chat-value", CHAT, aggregation, "count".equals(aggregation) ? null : "value");
    store("tx-1", customerId, CHAT, "{\"value\":-2}", IN_RANGE);

    assertThat(search(List.of(unpriced("chat-value", "{}"))).issues().getFirst().negativeQuantity())
        .isEqualTo(negative);
  }

  @Test
  void 그_달_인보이스를_발행한_고객만_확정_안내를_받는다() {
    UUID notInvoiced = customer("베타", null);
    meter("chat-count", CHAT, "count", null);
    store("tx-1", customerId, CHAT, "{}", IN_RANGE);
    store("tx-2", notInvoiced, CHAT, "{}", IN_RANGE);
    invoice(customerId, "2026-12");
    invoice(notInvoiced, "2026-11");

    List<EventIssueResponse> issues =
        search(
                List.of(
                    unpriced("chat-count", "{}"),
                    new UnpricedGroup(notInvoiced, "chat-count", Map.of())))
            .issues();

    assertThat(issues.get(0).actionHint()).contains("발행한 달");
    assertThat(issues.get(1).actionHint()).contains("단가를 등록하세요");
  }

  @Test
  void 최신순이고_시각이_같으면_번호와_미터_코드순이다() {
    meter("b-tokens", CHAT, "sum", "tokens");
    meter("a-tokens", CHAT, "max", "tokens");
    store("old", customerId, CHAT, "{}", IN_RANGE.minusDays(1));
    store("b", customerId, CHAT, "{}", IN_RANGE);
    store("B", customerId, "image", "{}", IN_RANGE);

    assertThat(search(ALL_PRICED).issues())
        .extracting(EventIssueResponse::transactionId, EventIssueResponse::billableMetricCode)
        .containsExactly(
            tuple("B", null),
            tuple("b", "a-tokens"),
            tuple("b", "b-tokens"),
            tuple("old", "a-tokens"),
            tuple("old", "b-tokens"));
  }

  @Test
  void 페이지를_나눠도_건수는_전체를_센다() {
    for (int index = 0; index < 5; index++) {
      store("tx-" + index, customerId, "image", "{}", IN_RANGE);
    }

    assertThat(transactionIds(search(ALL_PRICED, null, null, null, 1, 2)))
        .containsExactly("tx-2", "tx-3");
    assertThat(transactionIds(search(ALL_PRICED, null, null, null, 2, 2))).containsExactly("tx-4");
    IssuePage beyond = search(ALL_PRICED, null, null, null, 3, 2);
    assertThat(beyond.issues()).isEmpty();
    assertThat(beyond.summary()).isEqualTo(new Summary(5, 0, 0));
  }

  @Test
  void 사유를_고르면_그_사유의_행과_건수만_준다() {
    meter("chat-tokens", CHAT, "sum", "tokens");
    store("unknown", customerId, "image", "{}", IN_RANGE);
    store("invalid", customerId, CHAT, "{}", IN_RANGE);
    store("unpriced", customerId, CHAT, "{\"tokens\":1}", IN_RANGE);
    List<UnpricedGroup> groups = List.of(unpriced("chat-tokens", "{}"));

    assertThat(search(groups).summary()).isEqualTo(new Summary(1, 1, 1));
    for (String reason : List.of(UNKNOWN, INVALID, UNPRICED)) {
      IssuePage found = search(groups, null, reason, null, 0, 20);
      assertThat(found.issues()).extracting(EventIssueResponse::reason).containsExactly(reason);
      assertThat(found.summary().total()).isEqualTo(1);
    }
  }

  @Test
  void 고객과_글자로_거른다() {
    UUID beta = customer("베타 Corp", "ext-77");
    store("tx-Alpha", customerId, "image", "{}", IN_RANGE);
    store("tx-beta", beta, "image", "{}", IN_RANGE);

    assertThat(transactionIds(search(ALL_PRICED, beta, null, null, 0, 20)))
        .containsExactly("tx-beta");
    assertThat(transactionIds(search(ALL_PRICED, null, null, "ALPHA", 0, 20)))
        .containsExactly("tx-Alpha");
    assertThat(transactionIds(search(ALL_PRICED, null, null, "corp", 0, 20)))
        .containsExactly("tx-beta");
    assertThat(transactionIds(search(ALL_PRICED, null, null, "EXT-7", 0, 20)))
        .containsExactly("tx-beta");
    assertThat(search(ALL_PRICED, null, null, "%", 0, 20).summary().total()).isZero();
    assertThat(search(ALL_PRICED, null, null, " ", 0, 20).summary().total()).isEqualTo(2);
  }

  @Test
  void 기간의_시작은_넣고_끝은_뺀다() {
    store("before", customerId, "image", "{}", START.minusNanos(1000));
    store("first", customerId, "image", "{}", START);
    store("last", customerId, "image", "{}", CUTOFF.minusNanos(1000));
    store("cutoff", customerId, "image", "{}", CUTOFF);

    assertThat(transactionIds(search(ALL_PRICED))).containsExactly("last", "first");
  }

  @Test
  void 다른_도입사의_이벤트와_미터는_보지_않는다() {
    meter("chat-tokens", CHAT, "sum", "tokens");
    store("tx-1", customerId, CHAT, "{}", IN_RANGE);
    createOrganization();
    store("tx-2", customerId, CHAT, "{}", IN_RANGE);

    IssuePage found = search(ALL_PRICED);

    assertThat(transactionIds(found)).containsExactly("tx-2");
    assertThat(found.summary()).isEqualTo(new Summary(1, 0, 0));
  }

  @Test
  void 단가_없는_조합이_아주_많아도_찾는다() {
    meter("chat-count", CHAT, "count", null, "{model}");
    store("tx-1", customerId, CHAT, "{\"model\":\"model-4999\"}", IN_RANGE);
    List<UnpricedGroup> groups =
        Stream.iterate(0, index -> index + 1)
            .limit(5_000)
            .map(index -> unpriced("chat-count", "{\"model\":\"model-" + index + "\"}"))
            .toList();

    assertThat(transactionIds(search(groups))).containsExactly("tx-1");
  }

  private IssuePage search(List<UnpricedGroup> unpricedGroups) {
    return search(unpricedGroups, null, null, null, 0, 20);
  }

  private IssuePage search(
      List<UnpricedGroup> unpricedGroups,
      UUID onlyCustomerId,
      String reason,
      String text,
      int page,
      int size) {
    return eventIssueStore()
        .search(
            new IssueQuery(
                organizationId, MONTH, START, CUTOFF, onlyCustomerId, reason, text, page, size),
            unpricedGroups);
  }

  private static List<String> transactionIds(IssuePage page) {
    return page.issues().stream().map(EventIssueResponse::transactionId).toList();
  }

  private UnpricedGroup unpriced(String meterCode, String dimensionValues) {
    return new UnpricedGroup(
        customerId,
        meterCode,
        jsonMapper.readValue(dimensionValues, new TypeReference<Map<String, Object>>() {}));
  }

  private UUID customer(String name, String externalId) {
    return jdbcTemplate.queryForObject(
        "INSERT INTO customer (organization_id, name, external_id) VALUES (?, ?, ?) RETURNING id",
        UUID.class,
        organizationId,
        name,
        externalId);
  }

  private void invoice(UUID invoicedCustomerId, String period) {
    jdbcTemplate.update(
        "INSERT INTO invoice (organization_id, customer_id, customer_name, period, supply_amount, tax_amount, total_amount, cutoff_at, finalized_at) VALUES (?, ?, '고객', ?, 0, 0, 0, now(), now())",
        organizationId,
        invoicedCustomerId,
        period);
  }

  private void meter(String code, String eventType, String aggregation, String targetProperty) {
    meter(code, eventType, aggregation, targetProperty, "{}");
  }

  private void meter(
      String code,
      String eventType,
      String aggregation,
      String targetProperty,
      String dimensionProperties) {
    jdbcTemplate.update(
        "INSERT INTO billable_metric (organization_id, code, name, event_type, aggregation, target_property, dimension_properties) VALUES (?, ?, ?, ?, ?, ?, ?::varchar[])",
        organizationId,
        code,
        code,
        eventType,
        aggregation,
        targetProperty,
        dimensionProperties);
  }

  private void store(
      String transactionId,
      UUID eventCustomerId,
      String type,
      String properties,
      OffsetDateTime occurredAt) {
    eventStore()
        .insertAllMessagesIfAbsent(
            List.of(
                new EventMessageInsertion(
                    new EventIngestMessage(
                        EventIngestMessage.CURRENT_SCHEMA_VERSION,
                        organizationId,
                        null,
                        transactionId,
                        eventCustomerId,
                        type,
                        Map.of(),
                        occurredAt,
                        ACCEPTED_AT,
                        null,
                        null,
                        null),
                    properties)));
  }
}
