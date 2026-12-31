package com.meterengine.event.repository;

import com.meterengine.event.api.EventMeter;
import com.meterengine.event.api.EventMeters;
import com.meterengine.event.dto.UnbilledEventsResponse.FutureTimestamp;
import com.meterengine.event.dto.UnbilledEventsResponse.MetricCount;
import com.meterengine.event.dto.UnbilledEventsResponse.MetricCounts;
import com.meterengine.event.dto.UnbilledEventsResponse.TypeCount;
import com.meterengine.event.dto.UnbilledEventsResponse.UnmatchedType;
import com.meterengine.global.clickhouse.ClickHouseDateTime64;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.global.clickhouse.ClickHouseRecord;
import com.meterengine.global.security.BusinessEnvironmentContext;
import com.meterengine.global.time.BillingMonth;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

// 이벤트는 ClickHouse에, 과금 미터는 PostgreSQL에 있다. 몇 개 안 되는 미터를 조회의 매개변수로 보내 ClickHouse에서 맞춰 본다.
// 병합 전에는 같은 행이 둘 보일 수 있어 FINAL로 줄인다.
public class ClickHouseUnbilledEventStore implements UnbilledEventStore {

  private static final int SHOWN_TYPES = 20;
  private static final String COUNT = "count";
  private static final String COUNT_DISTINCT = "count_distinct";

  private static final String SELECTED_EVENTS =
      """
      FROM event FINAL
      WHERE organization_id = {organization_id:UUID}
        AND environment_scope_id = {environment_scope_id:UUID}
        AND occurred_at >= {occurred_from:DateTime64(6, 'UTC')}
        AND occurred_at < {occurred_before:DateTime64(6, 'UTC')}
      """;

  private static final String UNMATCHED_TYPES =
      "SELECT type, count() AS events "
          + SELECTED_EVENTS
          + " AND type NOT IN {metered_types:Array(String)}"
          + " GROUP BY type ORDER BY events DESC, type COLLATE 'en'";

  private static final String OCCURRENCE_SPAN =
      "SELECT count() AS events, min(occurred_at) AS earliest, max(occurred_at) AS latest "
          + SELECTED_EVENTS;

  private static final String IS_NUMBER =
      "(has(decimal_properties, property) OR has(oversized_number_properties, property))";
  // 고유 수는 숫자와 글자와 참거짓을 센다. 없는 속성의 글자는 빈 글자다.
  private static final String IS_DISTINCT_COUNTABLE =
      """
      (is_distinct AND (startsWith(property_texts[property], '"')
        OR property_texts[property] IN ('true', 'false')))
      """;
  private static final String IS_NOT_NUMBER = "NOT " + IS_NUMBER;
  private static final String IS_UNREADABLE =
      "NOT (%s OR %s)".formatted(IS_NUMBER, IS_DISTINCT_COUNTABLE);
  // 넣을 때 숫자를 지수 없이 쓰고 -0은 0으로 쓴다. 빼기로 시작하는 JSON 값은 0보다 작은 숫자뿐이다.
  private static final String IS_NEGATIVE = "startsWith(property_texts[property], '-')";

  // 이벤트마다 걸린 미터를 배열로 모은 뒤 미터별로 센다. 그 이벤트의 첫 미터일 때만 세면 이벤트를 한 번씩만 센 수가 된다.
  private static final String COUNT_BY_METER =
      """
      SELECT meter_code, count() AS events, countIf(meter_position = 1) AS first_seen_events
      FROM (
        SELECT arrayFilter(
          (code, event_type, property, is_distinct) -> event_type = type AND (%s),
          {meter_codes:Array(String)}, {meter_event_types:Array(String)},
          {meter_properties:Array(String)}, {meter_is_distinct:Array(Bool)}) AS caught_codes
        %s AND type IN {meter_event_types:Array(String)}
      )
      ARRAY JOIN caught_codes AS meter_code, arrayEnumerate(caught_codes) AS meter_position
      GROUP BY meter_code
      """;

  private final ClickHouseGateway clickHouseGateway;
  private final EventMeters eventMeters;

  public ClickHouseUnbilledEventStore(
      ClickHouseGateway clickHouseGateway, EventMeters eventMeters) {
    this.clickHouseGateway = clickHouseGateway;
    this.eventMeters = eventMeters;
  }

  @Override
  public UnmatchedType findUnmatchedTypes(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    Map<String, Object> parameters = eventParameters(organizationId, startAt, cutoffAt);
    parameters.put(
        "metered_types", valuesOf(activeMeters(organizationId, startAt), EventMeter::eventType));
    List<TypeCount> counts =
        clickHouseGateway.query(
            UNMATCHED_TYPES,
            parameters,
            record -> new TypeCount(record.string("type"), record.integer("events")));
    return new UnmatchedType(
        counts.stream().mapToLong(TypeCount::eventCount).sum(),
        counts.stream().limit(SHOWN_TYPES).toList());
  }

  @Override
  public MetricCounts findNonNumericValues(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    List<EventMeter> readingMeters =
        activeMeters(organizationId, startAt).stream()
            .filter(meter -> !COUNT.equals(meter.aggregation()))
            .toList();
    // property_texts는 큰 열이다. 고유 수를 세는 미터가 없으면 읽지 않아 157만 건에서 1.4초가 0.7초로 준다.
    String condition =
        readingMeters.stream().anyMatch(ClickHouseUnbilledEventStore::countsDistinct)
            ? IS_UNREADABLE
            : IS_NOT_NUMBER;
    return countByMeter(condition, readingMeters, organizationId, startAt, cutoffAt);
  }

  @Override
  public MetricCounts findNegativeQuantities(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    List<EventMeter> numericMeters =
        activeMeters(organizationId, startAt).stream()
            .filter(meter -> !COUNT.equals(meter.aggregation()))
            .filter(meter -> !countsDistinct(meter))
            .toList();
    return countByMeter(IS_NEGATIVE, numericMeters, organizationId, startAt, cutoffAt);
  }

  @Override
  public FutureTimestamp findFutureTimestamps(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime endAt, OffsetDateTime cutoffAt) {
    OffsetDateTime futureFrom = cutoffAt.isAfter(startAt) ? cutoffAt : startAt;
    return clickHouseGateway
        .query(
            OCCURRENCE_SPAN,
            eventParameters(organizationId, futureFrom, endAt),
            ClickHouseUnbilledEventStore::futureTimestamp)
        .getFirst();
  }

  private MetricCounts countByMeter(
      String condition,
      List<EventMeter> meters,
      UUID organizationId,
      OffsetDateTime startAt,
      OffsetDateTime cutoffAt) {
    if (meters.isEmpty()) {
      return new MetricCounts(0, List.of());
    }
    Map<String, Object> parameters = eventParameters(organizationId, startAt, cutoffAt);
    parameters.put("meter_codes", valuesOf(meters, EventMeter::code));
    parameters.put("meter_event_types", valuesOf(meters, EventMeter::eventType));
    parameters.put("meter_properties", valuesOf(meters, EventMeter::targetProperty));
    parameters.put(
        "meter_is_distinct", valuesOf(meters, ClickHouseUnbilledEventStore::countsDistinct));
    Map<String, CaughtEvents> caughtByCode =
        clickHouseGateway
            .query(
                COUNT_BY_METER.formatted(condition, SELECTED_EVENTS), parameters, CaughtEvents::of)
            .stream()
            .collect(Collectors.toMap(CaughtEvents::meterCode, Function.identity()));
    return new MetricCounts(
        caughtByCode.values().stream().mapToLong(CaughtEvents::firstSeenEvents).sum(),
        meters.stream()
            .map(EventMeter::code)
            .filter(caughtByCode::containsKey)
            .map(code -> new MetricCount(code, caughtByCode.get(code).events()))
            .toList());
  }

  private List<EventMeter> activeMeters(UUID organizationId, OffsetDateTime startAt) {
    YearMonth month = YearMonth.from(startAt.atZoneSameInstant(BillingMonth.ZONE));
    return eventMeters.findActive(organizationId, month);
  }

  private static boolean countsDistinct(EventMeter meter) {
    return COUNT_DISTINCT.equals(meter.aggregation());
  }

  private static <T> List<T> valuesOf(List<EventMeter> meters, Function<EventMeter, T> value) {
    return meters.stream().map(value).toList();
  }

  private static Map<String, Object> eventParameters(
      UUID organizationId, OffsetDateTime from, OffsetDateTime before) {
    Map<String, Object> parameters = new HashMap<>();
    parameters.put("organization_id", organizationId);
    parameters.put("environment_scope_id", BusinessEnvironmentContext.scopeId());
    parameters.put("occurred_from", ClickHouseDateTime64.nearestTextOf(from.toInstant()));
    parameters.put("occurred_before", ClickHouseDateTime64.nearestTextOf(before.toInstant()));
    return parameters;
  }

  private static FutureTimestamp futureTimestamp(ClickHouseRecord record) {
    long events = record.integer("events");
    if (events == 0) {
      return new FutureTimestamp(0, null, null);
    }
    return new FutureTimestamp(
        events,
        record.instant("earliest").atOffset(ZoneOffset.UTC),
        record.instant("latest").atOffset(ZoneOffset.UTC));
  }

  private record CaughtEvents(String meterCode, long events, long firstSeenEvents) {

    static CaughtEvents of(ClickHouseRecord record) {
      return new CaughtEvents(
          record.string("meter_code"),
          record.integer("events"),
          record.integer("first_seen_events"));
    }
  }
}
