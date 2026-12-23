package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.customer.api.CustomerKey;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventScope;
import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

// 이벤트 저장소의 구현이 모두 지켜야 하는 동작이다. 구현마다 이 시험을 물려받아 돌린다.
// event는 지울 수 없는 표라 넣은 행을 되돌려야 한다. 시험 메서드가 선언된 이 클래스에 붙여야 되돌려진다.
@Transactional
abstract class EventStoreContractTest {

  private static final String PROPERTIES = "{\"tokens\": 1520}";
  private static final Instant WINDOW_START = Instant.parse("2026-12-10T00:00:00Z");
  private static final Instant INSIDE_WINDOW = Instant.parse("2026-12-10T12:00:00.123456Z");
  private static final Instant WINDOW_END = Instant.parse("2026-12-11T00:00:00Z");

  protected abstract EventStore eventStore();

  protected abstract ReceivedEventCounts receivedEventCounts();

  // 저장소가 이벤트를 받을 수 있는 고객을 새 도입사에 만들어 돌려준다.
  protected abstract CustomerKey customerOfNewOrganization();

  @Test
  void 처음_넣은_이벤트의_키를_돌려준다() {
    EventMessageInsertion insertion = insertionOf(customerOfNewOrganization(), "tx-1");

    List<EventTransactionKey> inserted = eventStore().insertAllMessagesIfAbsent(List.of(insertion));

    assertThat(inserted).containsExactly(keyOf(insertion));
  }

  @Test
  void 이미_넣은_이벤트는_다시_넣지_않는다() {
    EventMessageInsertion insertion = insertionOf(customerOfNewOrganization(), "tx-1");
    eventStore().insertAllMessagesIfAbsent(List.of(insertion));

    List<EventTransactionKey> insertedAgain =
        eventStore().insertAllMessagesIfAbsent(List.of(insertion));

    assertThat(insertedAgain).isEmpty();
  }

  @Test
  void 한_묶음에서_이미_넣은_이벤트만_빼고_넣는다() {
    CustomerKey customer = customerOfNewOrganization();
    EventMessageInsertion stored = insertionOf(customer, "tx-1");
    EventMessageInsertion fresh = insertionOf(customer, "tx-2");
    eventStore().insertAllMessagesIfAbsent(List.of(stored));

    List<EventTransactionKey> inserted =
        eventStore().insertAllMessagesIfAbsent(List.of(stored, fresh));

    assertThat(inserted).containsExactly(keyOf(fresh));
  }

  @Test
  void transaction_id가_같아도_도입사가_다르면_따로_넣는다() {
    EventMessageInsertion insertion = insertionOf(customerOfNewOrganization(), "tx-1");
    EventMessageInsertion sameIdOfAnother = insertionOf(customerOfNewOrganization(), "tx-1");
    eventStore().insertAllMessagesIfAbsent(List.of(insertion));

    List<EventTransactionKey> inserted =
        eventStore().insertAllMessagesIfAbsent(List.of(sameIdOfAnother));

    assertThat(inserted).containsExactly(keyOf(sameIdOfAnother));
  }

  @Test
  void 넣은_이벤트는_이미_있는_것으로_찾는다() {
    EventMessageInsertion insertion = insertionOf(customerOfNewOrganization(), "tx-1");
    eventStore().insertAllMessagesIfAbsent(List.of(insertion));

    List<EventTransactionKey> existing =
        eventStore().findExistingTransactionKeys(List.of(keyOf(insertion)));

    assertThat(existing).containsExactly(keyOf(insertion));
  }

  @Test
  void 넣지_않은_이벤트는_찾지_않는다() {
    EventMessageInsertion insertion = insertionOf(customerOfNewOrganization(), "tx-1");

    List<EventTransactionKey> existing =
        eventStore().findExistingTransactionKeys(List.of(keyOf(insertion)));

    assertThat(existing).isEmpty();
  }

  @Test
  void 받은_시각이_구간_안인_이벤트를_도입사와_환경마다_센다() {
    CustomerKey customer = customerOfNewOrganization();
    eventStore()
        .insertAllMessagesIfAbsent(
            List.of(
                insertionOf(customer, "tx-1", INSIDE_WINDOW),
                insertionOf(customer, "tx-2", INSIDE_WINDOW)));

    Map<EventScope, Long> counts = receivedEventCounts().countByScope(WINDOW_START, WINDOW_END);

    assertThat(counts).containsEntry(scopeOf(customer), 2L);
  }

  @Test
  void 구간의_시작에_받은_이벤트는_세고_끝에_받은_이벤트는_세지_않는다() {
    CustomerKey customer = customerOfNewOrganization();
    eventStore()
        .insertAllMessagesIfAbsent(
            List.of(
                insertionOf(customer, "tx-at-start", WINDOW_START),
                insertionOf(customer, "tx-at-end", WINDOW_END)));

    Map<EventScope, Long> counts = receivedEventCounts().countByScope(WINDOW_START, WINDOW_END);

    assertThat(counts).containsEntry(scopeOf(customer), 1L);
  }

  @Test
  void 도입사가_다르면_따로_센다() {
    CustomerKey customer = customerOfNewOrganization();
    CustomerKey customerOfAnother = customerOfNewOrganization();
    eventStore()
        .insertAllMessagesIfAbsent(
            List.of(
                insertionOf(customer, "tx-1", INSIDE_WINDOW),
                insertionOf(customer, "tx-2", INSIDE_WINDOW),
                insertionOf(customerOfAnother, "tx-1", INSIDE_WINDOW)));

    Map<EventScope, Long> counts = receivedEventCounts().countByScope(WINDOW_START, WINDOW_END);

    assertThat(counts)
        .containsEntry(scopeOf(customer), 2L)
        .containsEntry(scopeOf(customerOfAnother), 1L);
  }

  @Test
  void 구간에_받은_이벤트가_없는_도입사는_결과에_없다() {
    CustomerKey customer = customerOfNewOrganization();
    eventStore().insertAllMessagesIfAbsent(List.of(insertionOf(customer, "tx-1", WINDOW_END)));

    Map<EventScope, Long> counts = receivedEventCounts().countByScope(WINDOW_START, WINDOW_END);

    assertThat(counts).doesNotContainKey(scopeOf(customer));
  }

  private static EventScope scopeOf(CustomerKey customer) {
    return new EventScope(
        customer.organizationId(), BusinessEnvironmentContext.scopeId(customer.environmentId()));
  }

  private static EventMessageInsertion insertionOf(CustomerKey customer, String transactionId) {
    return insertionOf(customer, transactionId, Instant.now());
  }

  private static EventMessageInsertion insertionOf(
      CustomerKey customer, String transactionId, Instant acceptedAt) {
    EventIngestMessage message =
        new EventIngestMessage(
            EventIngestMessage.CURRENT_SCHEMA_VERSION,
            customer.organizationId(),
            customer.environmentId(),
            transactionId,
            customer.customerId(),
            "api_call",
            Map.of("tokens", 1520),
            OffsetDateTime.now(),
            acceptedAt,
            UUID.randomUUID(),
            "api_key",
            UUID.randomUUID());
    return new EventMessageInsertion(message, PROPERTIES);
  }

  private static EventTransactionKey keyOf(EventMessageInsertion insertion) {
    return EventTransactionKey.of(insertion.message());
  }
}
