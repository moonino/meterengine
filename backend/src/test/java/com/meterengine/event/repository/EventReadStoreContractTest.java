package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.dto.Event;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.service.EventSearch;
import java.time.Instant;
import java.time.LocalDate;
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

// 이벤트를 읽는 저장소의 구현이 모두 지켜야 하는 동작이다. 구현마다 이 시험을 물려받아 돌린다.
// 고객은 어느 구현이든 PostgreSQL에 있다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
abstract class EventReadStoreContractTest {

  private static final UUID NO_ENVIRONMENT = null;
  private static final UUID ANY_CUSTOMER = null;
  private static final String ANY_TYPE = null;
  private static final String FROM = "2026-12-01";
  private static final String TO = "2026-12-31";
  private static final String IN_RANGE = "2026-12-10T12:00:00+09:00";
  private static final Instant ACCEPTED_AT = Instant.parse("2026-12-10T03:00:01.654321Z");
  private static final UUID REQUEST_ID = UUID.randomUUID();
  private static final UUID ACTOR_ID = UUID.randomUUID();
  private static final int FIRST_PAGE = 0;
  private static final int PAGE_SIZE = 20;

  @Autowired protected JdbcTemplate jdbcTemplate;

  private UUID organizationId;

  protected abstract EventStore eventStore();

  protected abstract EventReadStore eventReadStore();

  @BeforeEach
  void createOrganization() {
    organizationId = organization();
  }

  @Test
  void 저장한_값을_고객_이름과_함께_그대로_돌려준다() {
    UUID customerId = customer("아크메");
    store("tx-1", customerId, "chat", "{\"cost\":0.1234567890123456789}", IN_RANGE);

    Event event = eventReadStore().find(organizationId, "tx-1").orElseThrow();

    assertThat(event.customerId()).isEqualTo(customerId);
    assertThat(event.customerName()).isEqualTo("아크메");
    assertThat(event.type()).isEqualTo("chat");
    assertThat(event.propertiesJson()).contains("0.1234567890123456789");
    assertThat(event.occurredAt().toInstant())
        .isEqualTo(OffsetDateTime.parse(IN_RANGE).toInstant());
    assertThat(event.requestId()).isEqualTo(REQUEST_ID);
    assertThat(event.actorType()).isEqualTo("api_key");
    assertThat(event.actorId()).isEqualTo(ACTOR_ID);
  }

  @Test
  void 요청과_주체를_모르는_이벤트는_그_값이_비어_있다() {
    insert(
        new EventIngestMessage(
            EventIngestMessage.CURRENT_SCHEMA_VERSION,
            organizationId,
            NO_ENVIRONMENT,
            "tx-1",
            customer("아크메"),
            "chat",
            Map.of(),
            OffsetDateTime.parse(IN_RANGE),
            ACCEPTED_AT,
            null,
            null,
            null),
        "{}");

    Event event = eventReadStore().find(organizationId, "tx-1").orElseThrow();

    assertThat(event.requestId()).isNull();
    assertThat(event.actorType()).isNull();
    assertThat(event.actorId()).isNull();
  }

  @Test
  void 다른_도입사의_이벤트는_번호로도_목록으로도_나오지_않는다() {
    store("tx-1", customer("아크메"), "chat", "{}", IN_RANGE);
    UUID owner = organizationId;
    organizationId = organization();

    assertThat(eventReadStore().find(organizationId, "tx-1")).isEmpty();
    assertThat(transactionIds(search(null, null, null, null))).isEmpty();
    assertThat(eventReadStore().find(owner, "tx-1")).isPresent();
  }

  @Test
  void 특수문자가_든_번호도_찾는다() {
    String transactionId = "a\\b'c\"d\te/한글?%";
    store(transactionId, customer("아크메"), "chat", "{}", IN_RANGE);

    assertThat(eventReadStore().find(organizationId, transactionId)).isPresent();
    assertThat(transactionIds(search("\\B'C\"D\tE/한", null, null, null)))
        .containsExactly(transactionId);
  }

  @Test
  void 기간의_시작은_넣고_끝은_뺀다() {
    UUID customerId = customer("아크메");
    store("before", customerId, "chat", "{}", "2026-11-30T23:59:59.999999+09:00");
    store("first", customerId, "chat", "{}", "2026-12-01T00:00:00+09:00");
    store("last", customerId, "chat", "{}", "2026-12-31T23:59:59.999999+09:00");
    store("after", customerId, "chat", "{}", "2027-01-01T00:00:00+09:00");

    assertThat(transactionIds(search(null, null, null, null))).containsExactly("last", "first");
  }

  @Test
  void 저장소가_다룰_수_있는_시각보다_넓은_기간도_받는다() {
    store("tx-1", customer("아크메"), "chat", "{}", IN_RANGE);
    EventSearch everything =
        EventSearch.resolve(
            null, "-4000-01-01T00:00:00Z", "+200000-01-01T00:00:00Z", null, null, null, null);

    assertThat(transactionIds(everything)).containsExactly("tx-1");
  }

  @Test
  void 쪽을_나눠_받아도_겹치거나_빠지지_않는다() {
    UUID customerId = customer("아크메");
    for (int number = 1; number <= 5; number++) {
      store("tx-" + number, customerId, "chat", "{}", IN_RANGE);
    }
    EventSearch search = search(null, null, null, null);

    assertThat(pageIds(search, 0, 2)).containsExactly("tx-5", "tx-4");
    assertThat(pageIds(search, 1, 2)).containsExactly("tx-3", "tx-2");
    assertThat(pageIds(search, 2, 2)).containsExactly("tx-1");
  }

  @Test
  void 고객과_종류로_거르고_건수도_같은_조건으로_센다() {
    UUID acme = customer("아크메");
    UUID beta = customer("베타");
    store("acme-chat", acme, "chat", "{}", IN_RANGE);
    store("acme-embed", acme, "embed", "{}", IN_RANGE);
    store("beta-chat", beta, "chat", "{}", IN_RANGE);
    EventSearch search = search(null, null, null, null);

    assertThat(
            eventReadStore()
                .findPage(organizationId, acme, "chat", search, FIRST_PAGE, PAGE_SIZE)
                .stream()
                .map(Event::transactionId))
        .containsExactly("acme-chat");
    assertThat(eventReadStore().count(organizationId, acme, "chat", search)).isEqualTo(1);
    assertThat(eventReadStore().count(organizationId, acme, ANY_TYPE, search)).isEqualTo(2);
  }

  @ParameterizedTest
  @CsvSource({"TX-A", "서울", "EXT-9"})
  void 번호와_고객_이름과_외부_번호의_일부로_대소문자를_가리지_않고_찾는다(String query) {
    UUID seoul = customer("서울 고객");
    jdbcTemplate.update("UPDATE customer SET external_id = 'ext-9' WHERE id = ?", seoul);
    store("tx-a", seoul, "chat", "{}", IN_RANGE);
    store("tx-b", customer("부산 고객"), "chat", "{}", IN_RANGE);

    assertThat(transactionIds(search(query, null, null, null))).containsExactly("tx-a");
  }

  @Test
  void 검색어의_퍼센트는_글자다() {
    UUID customerId = customer("아크메");
    store("literal%value", customerId, "chat", "{}", IN_RANGE);
    store("other", customerId, "chat", "{}", IN_RANGE);

    assertThat(transactionIds(search("%", null, null, null))).containsExactly("literal%value");
  }

  @Test
  void 고객_이름을_한글_순서로_정렬하고_이름이_같으면_번호로_가른다() {
    store("tx-1", customer("하늘"), "chat", "{}", IN_RANGE);
    store("tx-2", customer("가람"), "chat", "{}", IN_RANGE);
    store("tx-3", customer("Beta"), "chat", "{}", IN_RANGE);
    store("tx-4", customer("alpha"), "chat", "{}", IN_RANGE);
    store("tx-0", customer("하늘"), "chat", "{}", IN_RANGE);

    assertThat(transactionIds(search(null, "customer_name", "asc", null)))
        .containsExactly("tx-2", "tx-0", "tx-1", "tx-4", "tx-3");
    assertThat(transactionIds(search(null, "customer_name", "desc", null)))
        .containsExactly("tx-3", "tx-4", "tx-1", "tx-0", "tx-2");
  }

  @Test
  void 종류와_받은_시각과_번호로_정렬한다() {
    UUID customerId = customer("아크메");
    store("tx-1", customerId, "하늘", "{}", IN_RANGE);
    store("tx-2", customerId, "가람", "{}", IN_RANGE);
    store("tx-3", customerId, "beta", "{}", IN_RANGE);

    assertThat(transactionIds(search(null, "type", "asc", null)))
        .containsExactly("tx-2", "tx-1", "tx-3");
    assertThat(transactionIds(search(null, "transaction_id", "asc", null)))
        .containsExactly("tx-1", "tx-2", "tx-3");
    assertThat(transactionIds(search(null, "received_at", "desc", null))).hasSize(3);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      textBlock =
          """
          {"model":"gpt"}                 | {"model":"gpt","token":1}          | true
          {"model":"gpt"}                 | {"model":"gpt-4"}                  | false
          {"model":"gpt"}                 | {"token":1}                        | false
          {"model":"gpt","token":1}       | {"model":"gpt","token":1,"x":2}    | true
          {"model":"gpt","token":1}       | {"model":"gpt","token":2}          | false
          {}                              | {"model":"gpt"}                    | true
          {"token":1}                     | {"token":1.0}                      | true
          {"token":1.50}                  | {"token":1.5}                      | true
          {"token":100}                   | {"token":1e2}                      | true
          {"token":1}                     | {"token":"1"}                      | false
          {"token":"1"}                   | {"token":1}                        | false
          {"token":0.1234567890123456789} | {"token":0.1234567890123456788}    | false
          {"cached":true}                 | {"cached":true}                    | true
          {"cached":true}                 | {"cached":"true"}                  | false
          {"note":null}                   | {"note":null}                      | true
          {"note":null}                   | {"model":"gpt"}                    | false
          {"path":"a\\\\b/한 \\"x\\"\\n"} | {"path":"a\\\\b/한 \\"x\\"\\n"}    | true
          {"a":{"b":1}}                   | {"a":{"b":1.0,"c":2}}              | true
          {"a":{"b":1}}                   | {"a":{"b":2}}                      | false
          {"a":{"b":1}}                   | {"b":1}                            | false
          {"a":{"b":null}}                | {"a":{"c":1}}                      | false
          {"a":{"b":"x/한\\\\"}}          | {"a":{"b":"x/한\\\\"}}             | true
          {"a":{}}                        | {"a":{"b":1}}                      | true
          {"a":{}}                        | {"a":[1]}                          | false
          {"a":[2,1]}                     | {"a":[1,2,3]}                      | true
          {"a":[4]}                       | {"a":[1,2,3]}                      | false
          {"a":["x"]}                     | {"a":"x"}                          | false
          {"a":"x"}                       | {"a":["x"]}                        | false
          {"a":[{"b":1}]}                 | {"a":[{"b":1,"c":2}]}              | true
          {"a":[]}                        | {"a":[1]}                          | true
          """)
  void 속성_조건을_품은_이벤트만_나온다(String condition, String stored, boolean found) {
    store("tx-1", customer("아크메"), "chat", stored, IN_RANGE);

    EventSearch search = search(null, null, null, condition);

    assertThat(transactionIds(search)).hasSize(found ? 1 : 0);
  }

  @Test
  void 속성을_뺀_목록은_속성만_비어_있다() {
    store("tx-1", customer("아크메"), "chat", "{\"blob\":\"x\"}", IN_RANGE);

    List<Event> events =
        eventReadStore()
            .findPageWithoutProperties(
                organizationId,
                ANY_CUSTOMER,
                ANY_TYPE,
                search(null, null, null, null),
                FIRST_PAGE,
                PAGE_SIZE);

    assertThat(events)
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.transactionId()).isEqualTo("tx-1");
              assertThat(event.propertiesJson()).isNull();
            });
  }

  @Test
  void 속성의_크기를_더하고_이벤트가_없으면_0이다() {
    EventSearch search = search(null, null, null, null);
    assertThat(propertiesBytes(search)).isZero();

    store("tx-1", customer("아크메"), "chat", "{\"blob\":\"한\"}", IN_RANGE);

    assertThat(propertiesBytes(search))
        .isGreaterThanOrEqualTo("{\"blob\":\"한\"}".getBytes().length);
  }

  @Test
  void 조건에_맞는_종류를_겹치지_않게_한글_순서로_돌려준다() {
    UUID customerId = customer("아크메");
    store("tx-1", customerId, "하늘", "{\"a\":1}", IN_RANGE);
    store("tx-2", customerId, "가람", "{\"a\":1}", IN_RANGE);
    store("tx-3", customerId, "가람", "{\"a\":1}", IN_RANGE);
    store("tx-4", customerId, "제외", "{\"a\":2}", IN_RANGE);

    assertThat(
            eventReadStore()
                .findTypes(organizationId, customerId, search(null, null, null, "{\"a\":1}")))
        .containsExactly("가람", "하늘");
  }

  @Test
  void 이벤트가_있는_달을_한국_시각으로_나눠_최신부터_돌려준다() {
    UUID customerId = customer("아크메");
    store("tx-1", customerId, "chat", "{}", "2026-10-31T14:59:59Z");
    store("tx-2", customerId, "chat", "{}", "2026-10-31T15:00:00Z");
    store("tx-3", customerId, "chat", "{}", "2025-12-31T15:00:00Z");

    assertThat(eventReadStore().findMonths(organizationId))
        .containsExactly("2026-11", "2026-10", "2026-01");
  }

  @Test
  void 날짜마다_한국_시각으로_나눠_세고_이벤트가_없는_날은_빼놓는다() {
    UUID customerId = customer("아크메");
    store("before", customerId, "chat", "{}", "2026-11-30T23:59:59.999999+09:00");
    store("first", customerId, "chat", "{}", "2026-12-01T00:00:00+09:00");
    store("late-night", customerId, "chat", "{}", "2026-12-01T23:59:59+09:00");
    store("utc", customerId, "chat", "{}", "2026-12-02T15:00:00Z");
    store("end", customerId, "chat", "{}", "2026-12-04T00:00:00+09:00");

    assertThat(
            eventReadStore()
                .countByDate(
                    organizationId,
                    OffsetDateTime.parse("2026-12-01T00:00:00+09:00"),
                    OffsetDateTime.parse("2026-12-04T00:00:00+09:00")))
        .containsOnly(
            Map.entry(LocalDate.of(2026, 12, 1), 2L), Map.entry(LocalDate.of(2026, 12, 3), 1L));
  }

  @Test
  void 다른_도입사의_이벤트는_날짜마다_센_수에_없다() {
    store("tx-1", customer("아크메"), "chat", "{}", IN_RANGE);

    assertThat(
            eventReadStore()
                .countByDate(
                    organization(),
                    OffsetDateTime.parse("2026-12-01T00:00:00+09:00"),
                    OffsetDateTime.parse("2027-01-01T00:00:00+09:00")))
        .isEmpty();
  }

  @Test
  void 저장한_종류의_이벤트만_있다고_답한다() {
    store("tx-1", customer("아크메"), "chat", "{}", IN_RANGE);

    assertThat(eventReadStore().existsWithType(organizationId, "chat")).isTrue();
    assertThat(eventReadStore().existsWithType(organizationId, "embed")).isFalse();
    assertThat(eventReadStore().existsWithType(organization(), "chat")).isFalse();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      textBlock =
          """
          {"token":10}            | true
          {"token":-0.5}          | true
          {"token":1e60}          | true
          {"token":"10"}          | false
          {"token":true}          | false
          {"token":null}          | false
          {"token":{"token":1}}   | false
          {"other":10}            | false
          """)
  void 속성이_숫자인_이벤트만_숫자_속성이_있다고_답한다(String stored, boolean numeric) {
    store("tx-1", customer("아크메"), "chat", stored, IN_RANGE);

    assertThat(eventReadStore().existsWithNumericProperty(organizationId, "chat", "token"))
        .isEqualTo(numeric);
    assertThat(eventReadStore().existsWithNumericProperty(organizationId, "embed", "token"))
        .isFalse();
  }

  private long propertiesBytes(EventSearch search) {
    return eventReadStore().sumPropertiesBytes(organizationId, ANY_CUSTOMER, ANY_TYPE, search);
  }

  private List<String> transactionIds(EventSearch search) {
    List<String> transactionIds = pageIds(search, FIRST_PAGE, PAGE_SIZE);
    assertThat(eventReadStore().count(organizationId, ANY_CUSTOMER, ANY_TYPE, search))
        .isEqualTo(transactionIds.size());
    return transactionIds;
  }

  private List<String> pageIds(EventSearch search, int page, int size) {
    return eventReadStore()
        .findPage(organizationId, ANY_CUSTOMER, ANY_TYPE, search, page, size)
        .stream()
        .map(Event::transactionId)
        .toList();
  }

  private static EventSearch search(String query, String sort, String order, String properties) {
    return EventSearch.resolve(null, FROM, TO, query, sort, order, properties);
  }

  private void store(
      String transactionId, UUID customerId, String type, String properties, String occurredAt) {
    insert(
        new EventIngestMessage(
            EventIngestMessage.CURRENT_SCHEMA_VERSION,
            organizationId,
            NO_ENVIRONMENT,
            transactionId,
            customerId,
            type,
            Map.of(),
            OffsetDateTime.parse(occurredAt),
            ACCEPTED_AT,
            REQUEST_ID,
            "api_key",
            ACTOR_ID),
        properties);
  }

  private void insert(EventIngestMessage message, String properties) {
    eventStore().insertAllMessagesIfAbsent(List.of(new EventMessageInsertion(message, properties)));
  }

  private UUID organization() {
    return jdbcTemplate.queryForObject(
        "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
  }

  private UUID customer(String name) {
    return jdbcTemplate.queryForObject(
        "INSERT INTO customer (organization_id, name) VALUES (?, ?) RETURNING id",
        UUID.class,
        organizationId,
        name);
  }
}
