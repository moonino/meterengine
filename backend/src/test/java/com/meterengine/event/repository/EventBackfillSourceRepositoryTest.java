package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.TestEvents;
import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// event는 지울 수 없는 표라 다른 시험이 남긴 행이 섞여 있다. 새 도입사의 키 바로 앞을 자리로 주어 이 시험의 행만 읽는다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class EventBackfillSourceRepositoryTest {

  private static final UUID NO_ENVIRONMENT = null;
  private static final String BEFORE_EVERY_TRANSACTION_ID = "";
  private static final OffsetDateTime OCCURRED_AT =
      OffsetDateTime.parse("2026-12-01T09:30:15.123456+09:00");
  private static final OffsetDateTime RECEIVED_AT =
      OffsetDateTime.parse("2026-12-01T00:30:16.654321Z");
  private static final Instant AFTER_RECEIVED = Instant.parse("2026-12-02T00:00:00Z");

  @Autowired private EventBackfillSourceRepository eventBackfillSourceRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private UUID organizationId;
  private UUID customerId;

  @BeforeEach
  void createCustomerOfNewOrganization() {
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
  void 자리_다음부터_키_차례로_한_묶음만큼_읽는다() {
    store("tx-3", RECEIVED_AT);
    store("tx-1", RECEIVED_AT);
    store("tx-2", RECEIVED_AT);

    List<EventMessageInsertion> page =
        eventBackfillSourceRepository.findPageAfter(startOfOrganization(), AFTER_RECEIVED, 2);

    assertThat(page)
        .extracting(insertion -> insertion.message().transactionId())
        .containsExactly("tx-1", "tx-2");
  }

  @Test
  void 자리로_준_이벤트는_다시_읽지_않는다() {
    store("tx-1", RECEIVED_AT);
    store("tx-2", RECEIVED_AT);

    List<EventMessageInsertion> page =
        eventBackfillSourceRepository.findPageAfter(Optional.of(keyOf("tx-1")), AFTER_RECEIVED, 1);

    assertThat(page)
        .extracting(insertion -> insertion.message().transactionId())
        .containsExactly("tx-2");
  }

  @Test
  void 받은_시각이_끝과_같거나_늦은_이벤트는_읽지_않는다() {
    store("tx-1", RECEIVED_AT);
    store("tx-2", OffsetDateTime.ofInstant(AFTER_RECEIVED, RECEIVED_AT.getOffset()));
    store("tx-3", RECEIVED_AT);

    List<EventMessageInsertion> page =
        eventBackfillSourceRepository.findPageAfter(startOfOrganization(), AFTER_RECEIVED, 2);

    assertThat(page)
        .extracting(insertion -> insertion.message().transactionId())
        .containsExactly("tx-1", "tx-3");
  }

  @Test
  void 자리가_없으면_표의_맨_앞_이벤트부터_읽는다() {
    store("tx-1", RECEIVED_AT);
    String firstTransactionId =
        jdbcTemplate.queryForObject(
            """
            SELECT transaction_id FROM event
            ORDER BY organization_id, environment_scope_id, transaction_id LIMIT 1
            """,
            String.class);

    List<EventMessageInsertion> page =
        eventBackfillSourceRepository.findPageAfter(
            Optional.empty(), Instant.parse("9999-01-01T00:00:00Z"), 1);

    assertThat(page)
        .extracting(insertion -> insertion.message().transactionId())
        .containsExactly(firstTransactionId);
  }

  @Test
  void 이벤트_한_행의_값을_넣을_때와_같은_꼴로_읽는다() {
    TestEvents.insert(
        jdbcTemplate,
        organizationId,
        "tx-1",
        customerId,
        "llm_request",
        "{\"tokens\": 1520}",
        OCCURRED_AT,
        RECEIVED_AT);

    EventMessageInsertion insertion =
        eventBackfillSourceRepository
            .findPageAfter(startOfOrganization(), AFTER_RECEIVED, 1)
            .getFirst();

    EventIngestMessage message = insertion.message();
    assertThat(EventTransactionKey.of(message)).isEqualTo(keyOf("tx-1"));
    assertThat(message.customerId()).isEqualTo(customerId);
    assertThat(message.type()).isEqualTo("llm_request");
    assertThat(message.occurredAt().toInstant()).isEqualTo(OCCURRED_AT.toInstant());
    assertThat(message.acceptedAt()).isEqualTo(RECEIVED_AT.toInstant());
    assertThat(insertion.properties()).isEqualTo("{\"tokens\": 1520}");
  }

  private void store(String transactionId, OffsetDateTime receivedAt) {
    TestEvents.insert(
        jdbcTemplate,
        organizationId,
        transactionId,
        customerId,
        "llm_request",
        "{}",
        OCCURRED_AT,
        receivedAt);
  }

  private Optional<EventTransactionKey> startOfOrganization() {
    return Optional.of(keyOf(BEFORE_EVERY_TRANSACTION_ID));
  }

  private EventTransactionKey keyOf(String transactionId) {
    return new EventTransactionKey(
        organizationId, BusinessEnvironmentContext.scopeId(NO_ENVIRONMENT), transactionId);
  }
}
