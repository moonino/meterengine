package com.meterengine.event.repository;

import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventScope;
import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.global.clickhouse.ClickHouseRecord;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

// ClickHouse에는 고유 제약이 없어 넣기 전에 이미 있는지 찾는다.
// 같은 transaction_id는 한 파티션에서 차례로 처리되므로(EventIngestMessage.key) 찾기와 넣기 사이에 같은 번호가 끼어들지 않는다.
public class ClickHouseEventStore implements EventStore, ReceivedEventCounts {

  private static final String EVENT_TABLE = "event";
  private static final DateTimeFormatter DATE_TIME_64 =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS").withZone(ZoneOffset.UTC);
  // 세 배열의 같은 자리가 이벤트 하나를 가리킨다. 병합 전에는 같은 행이 둘 보일 수 있어 DISTINCT로 줄인다.
  private static final String FIND_EXISTING_TRANSACTION_KEYS =
      """
      SELECT DISTINCT organization_id, environment_scope_id, transaction_id
      FROM event
      WHERE (organization_id, environment_scope_id, transaction_id) IN (
        SELECT organization_id, environment_scope_id, transaction_id
        FROM (
          SELECT
            {organization_ids:Array(UUID)} AS organization_id,
            {environment_scope_ids:Array(UUID)} AS environment_scope_id,
            {transaction_ids:Array(String)} AS transaction_id
        )
        ARRAY JOIN organization_id, environment_scope_id, transaction_id
      )
      """;

  // 병합 전에는 같은 행이 둘 보일 수 있어 FINAL로 줄인 뒤 센다. 사용량 조회가 보는 건수와 같다.
  private static final String COUNT_BY_SCOPE =
      """
      SELECT organization_id, environment_scope_id, count() AS events
      FROM event FINAL
      WHERE received_at >= {received_from:DateTime64(6, 'UTC')}
        AND received_at < {received_before:DateTime64(6, 'UTC')}
      GROUP BY organization_id, environment_scope_id
      """;

  private final ClickHouseGateway clickHouseGateway;

  public ClickHouseEventStore(ClickHouseGateway clickHouseGateway) {
    this.clickHouseGateway = clickHouseGateway;
  }

  @Override
  public List<EventTransactionKey> findExistingTransactionKeys(
      List<EventTransactionKey> transactionKeys) {
    return TransactionKeyLookups.split(transactionKeys).stream()
        .flatMap(lookup -> findExisting(lookup).stream())
        .toList();
  }

  private List<EventTransactionKey> findExisting(List<EventTransactionKey> lookup) {
    return clickHouseGateway.query(
        FIND_EXISTING_TRANSACTION_KEYS,
        Map.of(
            "organization_ids", lookup.stream().map(EventTransactionKey::organizationId).toList(),
            "environment_scope_ids",
                lookup.stream().map(EventTransactionKey::environmentScopeId).toList(),
            "transaction_ids", lookup.stream().map(EventTransactionKey::transactionId).toList()),
        ClickHouseEventStore::transactionKey);
  }

  @Override
  public List<EventTransactionKey> insertAllMessagesIfAbsent(
      List<EventMessageInsertion> insertions) {
    Set<EventTransactionKey> existing =
        new HashSet<>(
            findExistingTransactionKeys(
                insertions.stream().map(ClickHouseEventStore::transactionKey).toList()));
    List<EventMessageInsertion> absent =
        insertions.stream()
            .filter(insertion -> !existing.contains(transactionKey(insertion)))
            .toList();
    if (absent.isEmpty()) {
      return List.of();
    }
    clickHouseGateway.insert(EVENT_TABLE, absent.stream().map(ClickHouseEventStore::row).toList());
    return absent.stream().map(ClickHouseEventStore::transactionKey).toList();
  }

  @Override
  public Map<EventScope, Long> countByScope(Instant receivedFrom, Instant receivedBefore) {
    return clickHouseGateway
        .query(
            COUNT_BY_SCOPE,
            Map.of(
                "received_from", dateTime64(receivedFrom),
                "received_before", dateTime64(receivedBefore)),
            record -> Map.entry(scope(record), record.integer("events")))
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private static EventScope scope(ClickHouseRecord record) {
    return new EventScope(record.uuid("organization_id"), record.uuid("environment_scope_id"));
  }

  private static EventTransactionKey transactionKey(EventMessageInsertion insertion) {
    return EventTransactionKey.of(insertion.message());
  }

  private static EventTransactionKey transactionKey(ClickHouseRecord record) {
    return new EventTransactionKey(
        record.uuid("organization_id"),
        record.uuid("environment_scope_id"),
        record.string("transaction_id"));
  }

  // 값이 없는 열이 있어 Map.of 대신 HashMap을 쓴다.
  private static Map<String, Object> row(EventMessageInsertion insertion) {
    EventIngestMessage message = insertion.message();
    EventTransactionKey transactionKey = EventTransactionKey.of(message);
    Map<String, Object> row = new HashMap<>();
    row.put("organization_id", message.organizationId());
    row.put("environment_scope_id", transactionKey.environmentScopeId());
    row.put("transaction_id", message.transactionId());
    row.put("customer_id", message.customerId());
    row.put("type", message.type());
    row.put("properties", insertion.properties());
    TopLevelProperties topLevelProperties = TopLevelProperties.of(insertion.properties());
    row.put("property_texts", topLevelProperties.textByName());
    row.put("decimal_properties", topLevelProperties.decimalNames());
    row.put("oversized_number_properties", topLevelProperties.oversizedNumberNames());
    row.put("occurred_at", dateTime64(message.occurredAt().toInstant()));
    row.put("received_at", dateTime64(message.acceptedAt()));
    row.put("environment_id", message.environmentId());
    row.put("request_id", message.requestId());
    row.put("actor_type", message.actorType());
    row.put("actor_id", message.actorId());
    return row;
  }

  private static String dateTime64(Instant instant) {
    return DATE_TIME_64.format(instant);
  }
}
