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

  // 이벤트마다 걸린 미터를 배열로 모은 뒤 미터별로 센다. 그 이벤트의 첫 미터일 때만 세면 이벤트를 한 번씩만 센 수가 된다.
  private static final String COUNT_BY_METER =
      """
      SELECT meter_code, count() AS events, countIf(meter_position = 1) AS first_seen_events
      FROM (
        SELECT arrayFilter(code -> code != '', [%s]) AS caught_codes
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
        "metered_types",
        activeMeters(organizationId, startAt).stream().map(EventMeter::eventType).toList());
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
            .filter(ClickHouseMeter::readsProperty)
            .toList();
    return countByMeter(
        ClickHouseMeter::cannotRead, readingMeters, organizationId, startAt, cutoffAt);
  }

  @Override
  public MetricCounts findNegativeQuantities(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    List<EventMeter> numericMeters =
        activeMeters(organizationId, startAt).stream()
            .filter(ClickHouseMeter::readsNumber)
            .toList();
    return countByMeter(
        ClickHouseMeter::isNegative, numericMeters, organizationId, startAt, cutoffAt);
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
      Function<ClickHouseMeter, String> condition,
      List<EventMeter> meters,
      UUID organizationId,
      OffsetDateTime startAt,
      OffsetDateTime cutoffAt) {
    if (meters.isEmpty()) {
      return new MetricCounts(0, List.of());
    }
    Map<String, Object> parameters = eventParameters(organizationId, startAt, cutoffAt);
    parameters.putAll(ClickHouseMeter.parametersOf(meters));
    String caughtCodes =
        ClickHouseMeter.of(meters).stream()
            .map(
                meter ->
                    "if(%s AND (%s), %s, '')"
                        .formatted(meter.countsType(), condition.apply(meter), meter.code()))
            .collect(Collectors.joining(",\n"));
    Map<String, CaughtEvents> caughtByCode =
        clickHouseGateway
            .query(
                COUNT_BY_METER.formatted(caughtCodes, SELECTED_EVENTS),
                parameters,
                CaughtEvents::of)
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
