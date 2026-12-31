package com.meterengine.event.repository;

import com.meterengine.customer.api.CustomerName;
import com.meterengine.customer.api.CustomerNames;
import com.meterengine.event.dto.Event;
import com.meterengine.event.service.EventSearch;
import com.meterengine.global.clickhouse.ClickHouseDateTime64;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.global.clickhouse.ClickHouseRecord;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

// 이벤트는 ClickHouse에서, 고객 이름은 PostgreSQL에서 읽어 합친다.
// 병합 전에는 같은 행이 둘 보일 수 있어 건수와 목록은 FINAL로 줄인다.
public class ClickHouseEventReadStore implements EventReadStore {

  private static final String STORED_PROPERTIES = "properties";
  private static final String WITHOUT_PROPERTIES = "''";
  private static final String IN_ENVIRONMENT =
      "organization_id = {organization_id:UUID} AND environment_scope_id = {environment_scope_id:UUID}";
  private static final String OCCURRED_IN_RANGE =
      "occurred_at >= {occurred_from:DateTime64(6, 'UTC')} AND occurred_at < {occurred_before:DateTime64(6, 'UTC')}";
  private static final String OF_TYPE = "type = {type:String}";
  private static final String EVENT_COLUMNS =
      "transaction_id, customer_id, type, occurred_at, received_at, request_id, actor_type, actor_id";
  // 이름이 같은 고객은 순위도 같아 그 안에서 번호로 가른다.
  private static final String CUSTOMER_NAME_RANK =
      "transform(customer_id, {ranked_customer_ids:Array(UUID)}, {customer_ranks:Array(UInt32)}, 0)";

  private final ClickHouseGateway clickHouseGateway;
  private final CustomerNames customerNames;

  public ClickHouseEventReadStore(
      ClickHouseGateway clickHouseGateway, CustomerNames customerNames) {
    this.clickHouseGateway = clickHouseGateway;
    this.customerNames = customerNames;
  }

  @Override
  public long count(UUID organizationId, UUID customerId, String type, EventSearch search) {
    Filter filter = filter(organizationId, customerId, type, search);
    return single("SELECT count() AS value FROM event FINAL WHERE " + filter.sql(), filter);
  }

  @Override
  public List<Event> findPage(
      UUID organizationId, UUID customerId, String type, EventSearch search, int page, int size) {
    return queryPage(STORED_PROPERTIES, organizationId, customerId, type, search, page, size)
        .stream()
        .map(row -> row.event(row.properties()))
        .toList();
  }

  @Override
  public List<Event> findPageWithoutProperties(
      UUID organizationId, UUID customerId, String type, EventSearch search, int page, int size) {
    return queryPage(WITHOUT_PROPERTIES, organizationId, customerId, type, search, page, size)
        .stream()
        .map(row -> row.event(null))
        .toList();
  }

  @Override
  public long sumPropertiesBytes(
      UUID organizationId, UUID customerId, String type, EventSearch search) {
    Filter filter = filter(organizationId, customerId, type, search);
    return single(
        "SELECT sum(length(properties)) AS value FROM event FINAL WHERE " + filter.sql(), filter);
  }

  @Override
  public List<String> findTypes(UUID organizationId, UUID customerId, EventSearch search) {
    Filter filter = filter(organizationId, customerId, null, search);
    return clickHouseGateway.query(
        "SELECT DISTINCT type FROM event WHERE " + filter.sql() + " ORDER BY type COLLATE 'ko'",
        filter.valueByParameterName(),
        record -> record.string("type"));
  }

  @Override
  public List<String> findMonths(UUID organizationId) {
    return clickHouseGateway.query(
        "SELECT DISTINCT formatDateTime(occurred_at, '%Y-%m', 'Asia/Seoul') AS month FROM event WHERE "
            + IN_ENVIRONMENT
            + " ORDER BY month DESC",
        environmentParameters(organizationId),
        record -> record.string("month"));
  }

  @Override
  public Map<LocalDate, Long> countByDate(
      UUID organizationId, OffsetDateTime from, OffsetDateTime until) {
    Map<String, Object> parameters = environmentParameters(organizationId);
    parameters.put("occurred_from", ClickHouseDateTime64.nearestTextOf(from.toInstant()));
    parameters.put("occurred_before", ClickHouseDateTime64.nearestTextOf(until.toInstant()));
    return clickHouseGateway
        .query(
            "SELECT toString(toDate(occurred_at, 'Asia/Seoul')) AS event_date, count() AS events FROM event FINAL WHERE "
                + String.join(" AND ", IN_ENVIRONMENT, OCCURRED_IN_RANGE)
                + " GROUP BY event_date",
            parameters,
            record ->
                Map.entry(LocalDate.parse(record.string("event_date")), record.integer("events")))
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  @Override
  public boolean existsWithType(UUID organizationId, String type) {
    Map<String, Object> parameters = environmentParameters(organizationId);
    parameters.put("type", type);
    return exists(OF_TYPE, parameters);
  }

  @Override
  public boolean existsWithNumericProperty(UUID organizationId, String type, String property) {
    Map<String, Object> parameters = environmentParameters(organizationId);
    parameters.put("type", type);
    parameters.put("property", property);
    return exists(
        OF_TYPE
            + " AND (has(decimal_properties, {property:String}) OR has(oversized_number_properties, {property:String}))",
        parameters);
  }

  private boolean exists(String condition, Map<String, Object> parameters) {
    return !clickHouseGateway
        .query(
            "SELECT 1 AS found FROM event WHERE "
                + String.join(" AND ", IN_ENVIRONMENT, condition)
                + " LIMIT 1",
            parameters,
            record -> record.integer("found"))
        .isEmpty();
  }

  @Override
  public Optional<Event> find(UUID organizationId, String transactionId) {
    Map<String, Object> parameters = environmentParameters(organizationId);
    parameters.put("transaction_id", transactionId);
    List<StoredEvent> found =
        clickHouseGateway.query(
            "SELECT properties AS properties_text, "
                + EVENT_COLUMNS
                + " FROM event FINAL WHERE "
                + IN_ENVIRONMENT
                + " AND transaction_id = {transaction_id:String} LIMIT 1",
            parameters,
            StoredEvent::of);
    return withCustomerNames(organizationId, found).stream()
        .map(row -> row.event(row.properties()))
        .findFirst();
  }

  private List<NamedEvent> queryPage(
      String propertiesColumn,
      UUID organizationId,
      UUID customerId,
      String type,
      EventSearch search,
      int page,
      int size) {
    Filter filter = filter(organizationId, customerId, type, search);
    Map<String, Object> parameters = new HashMap<>(filter.valueByParameterName());
    if (sortsByCustomerName(search)) {
      parameters.putAll(customerRanks(organizationId));
    }
    parameters.put("page_size", size);
    parameters.put("skipped_rows", (long) page * size);
    String direction = "asc".equals(search.order()) ? "ASC" : "DESC";
    String sql =
        "SELECT %s AS properties_text, %s FROM event FINAL WHERE %s ORDER BY %s, transaction_id %s LIMIT {page_size:UInt64} OFFSET {skipped_rows:UInt64}"
            .formatted(
                propertiesColumn,
                EVENT_COLUMNS,
                filter.sql(),
                orderOf(search.sort(), direction),
                direction);
    return withCustomerNames(
        organizationId, clickHouseGateway.query(sql, parameters, StoredEvent::of));
  }

  private static String orderOf(String sort, String direction) {
    return switch (sort) {
      case "received_at" -> "received_at " + direction;
      case "transaction_id" -> "transaction_id " + direction;
      case "customer_name" -> CUSTOMER_NAME_RANK + " " + direction;
      case "type" -> "type " + direction + " COLLATE 'ko'";
      default -> "occurred_at " + direction;
    };
  }

  private static boolean sortsByCustomerName(EventSearch search) {
    return "customer_name".equals(search.sort());
  }

  // 한글 이름의 순서는 PostgreSQL이 정한다. ClickHouse에는 고객마다 몇 번째 이름인지만 넘긴다.
  private Map<String, Object> customerRanks(UUID organizationId) {
    List<UUID> customerIds = new ArrayList<>();
    List<Integer> ranks = new ArrayList<>();
    int rank = 0;
    String previousName = null;
    for (CustomerName customer : customerNames.findAllInNameOrder(organizationId)) {
      if (!customer.name().equals(previousName)) {
        rank++;
        previousName = customer.name();
      }
      customerIds.add(customer.customerId());
      ranks.add(rank);
    }
    return Map.of("ranked_customer_ids", customerIds, "customer_ranks", ranks);
  }

  private List<NamedEvent> withCustomerNames(UUID organizationId, List<StoredEvent> events) {
    if (events.isEmpty()) {
      return List.of();
    }
    List<UUID> customerIds = events.stream().map(StoredEvent::customerId).distinct().toList();
    Map<UUID, String> nameById =
        customerNames.findByIds(organizationId, customerIds).stream()
            .collect(Collectors.toMap(CustomerName::customerId, CustomerName::name));
    return events.stream()
        .map(event -> new NamedEvent(event, nameById.get(event.customerId())))
        .toList();
  }

  private Filter filter(UUID organizationId, UUID customerId, String type, EventSearch search) {
    List<String> conditions = new ArrayList<>();
    Map<String, Object> parameters = environmentParameters(organizationId);
    conditions.add(IN_ENVIRONMENT);
    conditions.add(OCCURRED_IN_RANGE);
    parameters.put(
        "occurred_from", ClickHouseDateTime64.nearestTextOf(search.fromAt().toInstant()));
    parameters.put(
        "occurred_before", ClickHouseDateTime64.nearestTextOf(search.toAt().toInstant()));
    if (customerId != null) {
      conditions.add("customer_id = {customer_id:UUID}");
      parameters.put("customer_id", customerId);
    }
    if (isGiven(type)) {
      conditions.add(OF_TYPE);
      parameters.put("type", type);
    }
    if (isGiven(search.query())) {
      conditions.add(
          "(position(lowerUTF8(transaction_id), lowerUTF8({query:String})) > 0"
              + " OR customer_id IN {matching_customer_ids:Array(UUID)})");
      parameters.put("query", search.query());
      parameters.put(
          "matching_customer_ids", customerNames.findIdsContaining(organizationId, search.query()));
    }
    if (isGiven(search.properties())) {
      ClickHousePropertyCondition condition = ClickHousePropertyCondition.of(search.properties());
      conditions.add(condition.sql());
      parameters.putAll(condition.valueByParameterName());
    }
    return new Filter(String.join(" AND ", conditions), parameters);
  }

  private static boolean isGiven(String value) {
    return value != null && !value.isBlank();
  }

  private static Map<String, Object> environmentParameters(UUID organizationId) {
    Map<String, Object> parameters = new HashMap<>();
    parameters.put("organization_id", organizationId);
    parameters.put("environment_scope_id", BusinessEnvironmentContext.scopeId());
    return parameters;
  }

  private long single(String sql, Filter filter) {
    return clickHouseGateway
        .query(sql, filter.valueByParameterName(), record -> record.integer("value"))
        .getFirst();
  }

  private record Filter(String sql, Map<String, Object> valueByParameterName) {}

  private record StoredEvent(
      String transactionId,
      UUID customerId,
      String type,
      String properties,
      Instant occurredAt,
      Instant receivedAt,
      UUID requestId,
      String actorType,
      UUID actorId) {

    private static StoredEvent of(ClickHouseRecord record) {
      return new StoredEvent(
          record.string("transaction_id"),
          record.uuid("customer_id"),
          record.string("type"),
          record.string("properties_text"),
          record.instant("occurred_at"),
          record.instant("received_at"),
          record.uuid("request_id"),
          record.string("actor_type"),
          record.uuid("actor_id"));
    }
  }

  private record NamedEvent(StoredEvent stored, String customerName) {

    private String properties() {
      return stored.properties();
    }

    private Event event(String propertiesJson) {
      return new Event(
          stored.transactionId(),
          stored.customerId(),
          customerName,
          stored.type(),
          propertiesJson,
          stored.occurredAt().atOffset(ZoneOffset.UTC),
          stored.receivedAt().atOffset(ZoneOffset.UTC),
          stored.requestId(),
          stored.actorType(),
          stored.actorId());
    }
  }
}
