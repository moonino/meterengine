package com.meterengine.event.repository;

import com.meterengine.customer.api.CustomerName;
import com.meterengine.customer.api.CustomerNames;
import com.meterengine.event.api.EventMeter;
import com.meterengine.event.api.EventMeters;
import com.meterengine.event.api.InvoicedCustomers;
import com.meterengine.event.api.UsagePriceDiagnostics.UnpricedGroup;
import com.meterengine.event.dto.EventIssueResponse;
import com.meterengine.event.dto.EventIssuesResponse.Summary;
import com.meterengine.global.clickhouse.ClickHouseDateTime64;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.global.clickhouse.ClickHouseRecord;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import tools.jackson.databind.json.JsonMapper;

// 이벤트는 ClickHouse에, 과금 미터와 고객과 인보이스는 PostgreSQL에 있다.
// 미터와 단가 없는 조합을 조회의 매개변수로 보내 ClickHouse에서 맞춰 보고, 이름과 발행 여부는 찾은 페이지에만 붙인다.
public class ClickHouseEventIssueStore implements EventIssueStore {

  private static final String UNKNOWN_EVENT_TYPE = "unknown_event_type";
  private static final String INVALID_TARGET_PROPERTY = "invalid_target_property";
  // 조합의 열쇠에서 값과 값 사이에 넣는다. JSON 글자 안의 줄바꿈은 \\n으로 적혀 있어 섞이지 않는다.
  private static final String KEY_SEPARATOR = "\n";
  private static final String NULL_TEXT = "null";

  private static final String UNKNOWN_TYPE_ISSUE = "[('', 'unknown_event_type', false)]";

  // 이벤트마다 문제를 (미터 코드, 사유, 음수인가)의 배열로 모은 뒤 문제 하나를 한 행으로 편다.
  // 병합 전에는 같은 행이 둘 보일 수 있어 FINAL로 줄인다.
  private static final String ISSUES =
      """
      FROM (
        SELECT transaction_id, customer_id, type, occurred_at, received_at, %s AS issues
        FROM event FINAL
        WHERE %s
      )
      ARRAY JOIN issues AS issue
      %s
      """;
  private static final String COUNT_BY_REASON = "SELECT issue.2 AS reason, count() AS issue_count ";
  private static final String ISSUE_COLUMNS =
      """
      SELECT transaction_id, customer_id, type, occurred_at, received_at,
        issue.1 AS meter_code, issue.2 AS reason, toUInt8(issue.3) AS is_negative
      """;
  // ClickHouse는 글자를 바이트 순서로 비교한다. 미터가 없는 행은 코드가 빈 글자라 맨 앞에 온다.
  private static final String IN_PAGE =
      " ORDER BY occurred_at DESC, transaction_id, meter_code LIMIT {page_size:UInt64} OFFSET {skipped_rows:UInt64}";

  private final ClickHouseGateway clickHouseGateway;
  private final EventMeters eventMeters;
  private final CustomerNames customerNames;
  private final InvoicedCustomers invoicedCustomers;
  private final JsonMapper jsonMapper;

  public ClickHouseEventIssueStore(
      ClickHouseGateway clickHouseGateway,
      EventMeters eventMeters,
      CustomerNames customerNames,
      InvoicedCustomers invoicedCustomers,
      JsonMapper jsonMapper) {
    this.clickHouseGateway = clickHouseGateway;
    this.eventMeters = eventMeters;
    this.customerNames = customerNames;
    this.invoicedCustomers = invoicedCustomers;
    this.jsonMapper = jsonMapper;
  }

  @Override
  public IssuePage search(IssueQuery query, List<UnpricedGroup> unpricedGroups) {
    List<EventMeter> meters = eventMeters.findActive(query.organizationId(), query.month());
    Map<String, EventMeter> meterByCode =
        meters.stream().collect(Collectors.toMap(EventMeter::code, Function.identity()));
    List<UnpricedGroup> matchingGroups =
        unpricedGroups.stream()
            .filter(group -> meterByCode.containsKey(group.billableMetricCode()))
            .toList();
    Set<String> unpricedMeterCodes =
        matchingGroups.stream().map(UnpricedGroup::billableMetricCode).collect(Collectors.toSet());
    Map<String, Object> parameters = parametersOf(query, meters);
    parameters.put(
        "unpriced_keys",
        matchingGroups.stream()
            .map(group -> unpricedKey(group, meterByCode.get(group.billableMetricCode())))
            .toList());
    String issues =
        ISSUES.formatted(
            issuesOfEvent(meters, unpricedMeterCodes),
            eventCondition(query),
            query.reason() == null ? "" : "WHERE issue.2 = {reason:String}");

    Summary summary = countByReason(issues, parameters);
    if (summary.total() <= query.skippedRows()) {
      return new IssuePage(List.of(), summary);
    }
    List<FoundIssue> page =
        clickHouseGateway.query(ISSUE_COLUMNS + issues + IN_PAGE, parameters, FoundIssue::of);
    return new IssuePage(responses(query, page, meterByCode), summary);
  }

  private static String issuesOfEvent(List<EventMeter> meters, Set<String> unpricedMeterCodes) {
    if (meters.isEmpty()) {
      return UNKNOWN_TYPE_ISSUE;
    }
    String issueByMeter =
        ClickHouseMeter.of(meters).stream()
            .map(meter -> issueOfMeter(meter, unpricedMeterCodes.contains(meter.meter().code())))
            .collect(Collectors.joining(",\n"));
    return """
        if(type IN {meter_event_types:Array(String)},
          arrayFilter(issue -> issue.2 != '', [%s]),
          %s)
        """
        .formatted(issueByMeter, UNKNOWN_TYPE_ISSUE);
  }

  // 단가가 모두 있는 미터는 조합의 열쇠를 만들지 않는다.
  private static String issueOfMeter(ClickHouseMeter meter, boolean hasUnpricedGroup) {
    return "(%s, multiIf(NOT (%s), '', %s, 'invalid_target_property', %s, 'unpriced_usage', ''), %s)"
        .formatted(
            meter.code(),
            meter.countsType(),
            meter.cannotRead(),
            hasUnpricedGroup ? isUnpriced(meter) : "false",
            hasUnpricedGroup ? meter.isNegative() : "false");
  }

  private static String isUnpriced(ClickHouseMeter meter) {
    List<String> parts = new ArrayList<>(List.of(meter.code(), "toString(customer_id)"));
    parts.addAll(meter.dimensionKeys());
    return "concat(%s) IN {unpriced_keys:Array(String)}".formatted(String.join(", '\\n', ", parts));
  }

  private Summary countByReason(String issues, Map<String, Object> parameters) {
    Map<String, Long> countByReason =
        clickHouseGateway
            .query(
                COUNT_BY_REASON + issues + " GROUP BY reason",
                parameters,
                record -> Map.entry(record.string("reason"), record.integer("issue_count")))
            .stream()
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    return new Summary(
        countByReason.getOrDefault(UNKNOWN_EVENT_TYPE, 0L),
        countByReason.getOrDefault(INVALID_TARGET_PROPERTY, 0L),
        countByReason.getOrDefault("unpriced_usage", 0L));
  }

  private Map<String, Object> parametersOf(IssueQuery query, List<EventMeter> meters) {
    Map<String, Object> parameters = new HashMap<>(ClickHouseMeter.parametersOf(meters));
    parameters.put("organization_id", query.organizationId());
    parameters.put("environment_scope_id", BusinessEnvironmentContext.scopeId());
    parameters.put(
        "occurred_from", ClickHouseDateTime64.nearestTextOf(query.startAt().toInstant()));
    parameters.put(
        "occurred_before", ClickHouseDateTime64.nearestTextOf(query.cutoffAt().toInstant()));
    if (query.customerId() != null) {
      parameters.put("customer_id", query.customerId());
    }
    if (query.hasText()) {
      parameters.put("text", query.text());
      parameters.put(
          "matching_customer_ids",
          customerNames.findIdsContaining(query.organizationId(), query.text()));
    }
    if (query.reason() != null) {
      parameters.put("reason", query.reason());
    }
    parameters.put("page_size", query.size());
    parameters.put("skipped_rows", query.skippedRows());
    return parameters;
  }

  private static String eventCondition(IssueQuery query) {
    List<String> conditions = new ArrayList<>();
    conditions.add("organization_id = {organization_id:UUID}");
    conditions.add("environment_scope_id = {environment_scope_id:UUID}");
    conditions.add("occurred_at >= {occurred_from:DateTime64(6, 'UTC')}");
    conditions.add("occurred_at < {occurred_before:DateTime64(6, 'UTC')}");
    if (query.customerId() != null) {
      conditions.add("customer_id = {customer_id:UUID}");
    }
    if (query.hasText()) {
      conditions.add(
          "(position(lowerUTF8(transaction_id), lowerUTF8({text:String})) > 0"
              + " OR customer_id IN {matching_customer_ids:Array(UUID)})");
    }
    return String.join(" AND ", conditions);
  }

  // 이벤트를 넣을 때와 같은 방법으로 값을 글자로 바꿔야 ClickHouse가 만드는 열쇠와 같다.
  private String unpricedKey(UnpricedGroup group, EventMeter meter) {
    TopLevelProperties dimensions =
        TopLevelProperties.of(jsonMapper.writeValueAsString(group.valueByDimension()));
    List<String> parts = new ArrayList<>();
    parts.add(group.billableMetricCode());
    parts.add(group.customerId().toString());
    for (String name : meter.dimensionProperties()) {
      String text = dimensions.textByName().getOrDefault(name, NULL_TEXT);
      parts.add(
          dimensions.decimalNames().contains(name)
              ? new BigDecimal(text).stripTrailingZeros().toPlainString()
              : text);
    }
    return String.join(KEY_SEPARATOR, parts);
  }

  private List<EventIssueResponse> responses(
      IssueQuery query, List<FoundIssue> page, Map<String, EventMeter> meterByCode) {
    List<UUID> customerIds = page.stream().map(FoundIssue::customerId).distinct().toList();
    Map<UUID, String> nameById =
        customerNames.findByIds(query.organizationId(), customerIds).stream()
            .collect(Collectors.toMap(CustomerName::customerId, CustomerName::name));
    Set<UUID> invoiced =
        invoicedCustomers.findInvoiced(query.organizationId(), query.month(), customerIds);
    return page.stream()
        .map(
            issue ->
                issue.response(
                    nameById.get(issue.customerId()),
                    meterByCode.get(issue.meterCode()),
                    invoiced.contains(issue.customerId())))
        .toList();
  }

  private record FoundIssue(
      String transactionId,
      UUID customerId,
      String type,
      Instant occurredAt,
      Instant receivedAt,
      String meterCode,
      String reason,
      boolean negative) {

    static FoundIssue of(ClickHouseRecord record) {
      return new FoundIssue(
          record.string("transaction_id"),
          record.uuid("customer_id"),
          record.string("type"),
          record.instant("occurred_at"),
          record.instant("received_at"),
          record.string("meter_code"),
          record.string("reason"),
          record.integer("is_negative") == 1);
    }

    EventIssueResponse response(String customerName, EventMeter meter, boolean invoiced) {
      return switch (reason) {
        case UNKNOWN_EVENT_TYPE ->
            response(customerName, null, null, EventIssueHint.unknownEventType(), false);
        case INVALID_TARGET_PROPERTY ->
            response(
                customerName,
                meter.code(),
                meter.targetProperty(),
                EventIssueHint.invalidTargetProperty(),
                false);
        default ->
            response(
                customerName,
                meter.code(),
                meter.targetProperty(),
                invoiced
                    ? EventIssueHint.unpricedUsageAfterInvoice()
                    : EventIssueHint.unpricedUsage(),
                negative);
      };
    }

    private EventIssueResponse response(
        String customerName,
        String billableMetricCode,
        String targetProperty,
        String hint,
        boolean negativeQuantity) {
      return new EventIssueResponse(
          transactionId,
          customerId,
          customerName,
          type,
          occurredAt.atOffset(ZoneOffset.UTC),
          receivedAt.atOffset(ZoneOffset.UTC),
          reason,
          billableMetricCode,
          targetProperty,
          hint,
          negativeQuantity);
    }
  }
}
