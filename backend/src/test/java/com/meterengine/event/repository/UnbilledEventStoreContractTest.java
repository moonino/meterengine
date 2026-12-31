package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.UnbilledEventsResponse.FutureTimestamp;
import com.meterengine.event.dto.UnbilledEventsResponse.MetricCount;
import com.meterengine.event.dto.UnbilledEventsResponse.MetricCounts;
import com.meterengine.event.dto.UnbilledEventsResponse.TypeCount;
import com.meterengine.event.dto.UnbilledEventsResponse.UnmatchedType;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// 청구에 들어가지 못하는 이벤트를 세는 저장소의 구현이 모두 지켜야 하는 동작이다. 구현마다 이 시험을 물려받아 돌린다.
// 과금 미터는 어느 구현이든 PostgreSQL에 있다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
abstract class UnbilledEventStoreContractTest {

  private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-01T00:00:00+09:00");
  private static final OffsetDateTime CUTOFF = OffsetDateTime.parse("2026-12-20T00:00:00+09:00");
  private static final OffsetDateTime END = OffsetDateTime.parse("2027-01-01T00:00:00+09:00");
  private static final OffsetDateTime BEFORE_CUTOFF = CUTOFF.minusSeconds(1);
  private static final String CHAT = "chat";

  @Autowired protected JdbcTemplate jdbcTemplate;

  private UUID organizationId;
  private UUID customerId;

  protected abstract EventStore eventStore();

  protected abstract UnbilledEventStore unbilledEventStore();

  @BeforeEach
  void createOrganization() {
    organizationId =
        jdbcTemplate.queryForObject(
            "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
    customerId =
        jdbcTemplate.queryForObject(
            "INSERT INTO customer (organization_id, name) VALUES (?, '고객') RETURNING id",
            UUID.class,
            organizationId);
  }

  @Test
  void 미터가_없는_종류를_많은_순으로_세고_건수가_같으면_이름순이다() {
    meter("chat-tokens", CHAT, "sum", "tokens");
    store("tx-1", CHAT, "{\"tokens\":1}", BEFORE_CUTOFF);
    store("tx-2", "image", "{}", BEFORE_CUTOFF);
    store("tx-3", "audio", "{}", BEFORE_CUTOFF);
    store("tx-4", "video", "{}", BEFORE_CUTOFF);
    store("tx-5", "video", "{}", BEFORE_CUTOFF);

    assertThat(unmatchedTypes())
        .isEqualTo(
            new UnmatchedType(
                4,
                List.of(
                    new TypeCount("video", 2),
                    new TypeCount("audio", 1),
                    new TypeCount("image", 1))));
  }

  @Test
  void 미터가_하나도_없으면_모든_종류가_미터_없음이다() {
    store("tx-1", CHAT, "{}", BEFORE_CUTOFF);

    assertThat(unmatchedTypes()).isEqualTo(new UnmatchedType(1, List.of(new TypeCount(CHAT, 1))));
    assertThat(nonNumericValues()).isEqualTo(new MetricCounts(0, List.of()));
    assertThat(negativeQuantities()).isEqualTo(new MetricCounts(0, List.of()));
  }

  @Test
  void 미터_없는_종류는_스무_개까지_보여_주고_건수는_모두_센다() {
    for (int index = 0; index < 21; index++) {
      store("tx-" + index, "type-" + index, "{}", BEFORE_CUTOFF);
    }

    assertThat(unmatchedTypes().types()).hasSize(20);
    assertThat(unmatchedTypes().eventCount()).isEqualTo(21);
  }

  @Test
  void 보관한_미터는_없는_것으로_본다() {
    meter("chat-tokens", CHAT, "sum", "tokens");
    jdbcTemplate.update(
        "UPDATE billable_metric SET archived_at = now() WHERE organization_id = ?", organizationId);
    store("tx-1", CHAT, "{}", BEFORE_CUTOFF);

    assertThat(unmatchedTypes().eventCount()).isEqualTo(1);
    assertThat(nonNumericValues().eventCount()).isZero();
  }

  @ParameterizedTest
  @CsvSource({"2026-12, 0", "2027-01, 1"})
  void 미터는_시작하는_달부터_센다(String activeFrom, long unmatched) {
    meter("chat-tokens", CHAT, "sum", "tokens");
    jdbcTemplate.update(
        "UPDATE billable_metric SET active_from = ? WHERE organization_id = ?",
        activeFrom,
        organizationId);
    store("tx-1", CHAT, "{}", BEFORE_CUTOFF);

    assertThat(unmatchedTypes().eventCount()).isEqualTo(unmatched);
  }

  @ParameterizedTest
  @CsvSource({"2026-11, 2026-12, 1", "2026-12, 2027-01, 0", "2027-01, 2027-02, 1"})
  void 보관한_미터도_쓰던_달에는_있는_것으로_본다(String activeFrom, String activeUntil, long unmatched) {
    meter("chat-tokens", CHAT, "sum", "tokens");
    jdbcTemplate.update(
        "UPDATE billable_metric SET archived_at = now() WHERE organization_id = ?", organizationId);
    jdbcTemplate.update(
        "INSERT INTO billable_metric_period (id, organization_id, billable_metric_code, active_from, active_until) VALUES (gen_random_uuid(), ?, 'chat-tokens', ?, ?)",
        organizationId,
        activeFrom,
        activeUntil);
    store("tx-1", CHAT, "{}", BEFORE_CUTOFF);

    assertThat(unmatchedTypes().eventCount()).isEqualTo(unmatched);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"value\":3}         | 0 | 0",
        "{\"value\":1e60}      | 0 | 0",
        "{\"value\":\"3\"}     | 1 | 0",
        "{\"value\":\"\"}      | 1 | 0",
        "{\"value\":true}      | 1 | 0",
        "{\"value\":null}      | 1 | 1",
        "{\"value\":[1]}       | 1 | 1",
        "{\"value\":{\"a\":1}} | 1 | 1",
        "{\"other\":3}         | 1 | 1",
      })
  void 숫자_집계는_숫자만_고유_수는_숫자와_글자와_참거짓만_읽을_수_있다(
      String properties, long unreadableBySum, long unreadableByDistinct) {
    store("tx-1", CHAT, properties, BEFORE_CUTOFF);

    meter("a-count", CHAT, "count", null);
    assertThat(nonNumericValues().eventCount()).isZero();
    meter("b-distinct", CHAT, "count_distinct", "value");
    assertThat(nonNumericValues().eventCount()).isEqualTo(unreadableByDistinct);
    meter("c-sum", CHAT, "sum", "value");
    assertThat(nonNumericValues().eventCount()).isEqualTo(unreadableBySum);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"value\":3}     | 0",
        "{\"value\":1e60}  | 0",
        "{\"value\":\"3\"} | 1",
        "{\"value\":true}  | 1",
        "{\"value\":null}  | 1",
        "{\"other\":3}     | 1",
      })
  void 고유_수_미터가_없어도_숫자가_아닌_값을_센다(String properties, long unreadable) {
    meter("chat-value", CHAT, "sum", "value");
    store("tx-1", CHAT, properties, BEFORE_CUTOFF);

    assertThat(nonNumericValues().eventCount()).isEqualTo(unreadable);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"value\":-0.5}   | 1",
        "{\"value\":-1e60}  | 1",
        "{\"value\":-1e-40} | 1",
        "{\"value\":0}      | 0",
        "{\"value\":-0}     | 0",
        "{\"value\":-0.0}   | 0",
        "{\"value\":2}      | 0",
        "{\"value\":\"-2\"} | 0",
        "{\"other\":-2}     | 0",
      })
  void 영보다_작은_숫자만_음수로_센다(String properties, long negative) {
    meter("chat-value", CHAT, "sum", "value");
    store("tx-1", CHAT, properties, BEFORE_CUTOFF);

    assertThat(negativeQuantities().eventCount()).isEqualTo(negative);
  }

  @Test
  void 건수와_고유_수는_음수를_세지_않는다() {
    meter("chat-count", CHAT, "count", null);
    meter("chat-distinct", CHAT, "count_distinct", "value");
    store("tx-1", CHAT, "{\"value\":-2}", BEFORE_CUTOFF);

    assertThat(negativeQuantities()).isEqualTo(new MetricCounts(0, List.of()));
  }

  @Test
  void 여러_미터에_걸린_이벤트는_한_번만_세고_미터는_코드순이다() {
    meter("b-output", CHAT, "sum", "output");
    meter("a-input", CHAT, "max", "input");
    meter("c-image", "image", "sum", "input");
    store("both", CHAT, "{\"input\":-1,\"output\":-1}", BEFORE_CUTOFF);
    store("output-only", CHAT, "{\"input\":1,\"output\":-1}", BEFORE_CUTOFF);
    store("neither", CHAT, "{}", BEFORE_CUTOFF);

    assertThat(negativeQuantities())
        .isEqualTo(
            new MetricCounts(
                2, List.of(new MetricCount("a-input", 1), new MetricCount("b-output", 2))));
    assertThat(nonNumericValues())
        .isEqualTo(
            new MetricCounts(
                1, List.of(new MetricCount("a-input", 1), new MetricCount("b-output", 1))));
  }

  @Test
  void 기간의_시작은_넣고_끝은_뺀다() {
    store("before", CHAT, "{}", START.minusNanos(1000));
    store("first", CHAT, "{}", START);
    store("last", CHAT, "{}", CUTOFF.minusNanos(1000));
    store("cutoff", CHAT, "{}", CUTOFF);

    assertThat(unmatchedTypes().eventCount()).isEqualTo(2);
  }

  @Test
  void 기준_시각부터_그_달_끝까지를_미래로_세고_가장_이른_시각과_늦은_시각을_준다() {
    OffsetDateTime latest = END.minusNanos(1000);
    store("past", CHAT, "{}", BEFORE_CUTOFF);
    store("cutoff", CHAT, "{}", CUTOFF);
    store("latest", CHAT, "{}", latest);
    store("next-month", CHAT, "{}", END);

    FutureTimestamp future = futureTimestamps();

    assertThat(future.eventCount()).isEqualTo(2);
    assertThat(future.earliestOccurredAt()).isEqualTo(CUTOFF);
    assertThat(future.latestOccurredAt()).isEqualTo(latest);
  }

  @Test
  void 미래_이벤트가_없으면_시각이_비어_있다() {
    assertThat(futureTimestamps()).isEqualTo(new FutureTimestamp(0, null, null));
  }

  @Test
  void 다른_도입사의_이벤트와_미터는_보지_않는다() {
    meter("chat-tokens", CHAT, "sum", "tokens");
    store("tx-1", CHAT, "{}", BEFORE_CUTOFF);
    createOrganization();
    store("tx-2", CHAT, "{}", BEFORE_CUTOFF);

    assertThat(unmatchedTypes().eventCount()).isEqualTo(1);
    assertThat(nonNumericValues().eventCount()).isZero();
  }

  private UnmatchedType unmatchedTypes() {
    return unbilledEventStore().findUnmatchedTypes(organizationId, START, CUTOFF);
  }

  private MetricCounts nonNumericValues() {
    return unbilledEventStore().findNonNumericValues(organizationId, START, CUTOFF);
  }

  private MetricCounts negativeQuantities() {
    return unbilledEventStore().findNegativeQuantities(organizationId, START, CUTOFF);
  }

  private FutureTimestamp futureTimestamps() {
    return unbilledEventStore().findFutureTimestamps(organizationId, START, END, CUTOFF);
  }

  private void meter(String code, String eventType, String aggregation, String targetProperty) {
    jdbcTemplate.update(
        "INSERT INTO billable_metric (organization_id, code, name, event_type, aggregation, target_property, dimension_properties) VALUES (?, ?, ?, ?, ?, ?, '{}')",
        organizationId,
        code,
        code,
        eventType,
        aggregation,
        targetProperty);
  }

  private void store(
      String transactionId, String type, String properties, OffsetDateTime occurredAt) {
    eventStore()
        .insertAllMessagesIfAbsent(
            List.of(
                new EventMessageInsertion(
                    new EventIngestMessage(
                        EventIngestMessage.CURRENT_SCHEMA_VERSION,
                        organizationId,
                        null,
                        transactionId,
                        customerId,
                        type,
                        Map.of(),
                        occurredAt,
                        Instant.parse("2026-12-10T03:00:00Z"),
                        null,
                        null,
                        null),
                    properties)));
  }
}
