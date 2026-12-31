package com.meterengine.event.repository;

import com.meterengine.event.dto.UnbilledEventsResponse.FutureTimestamp;
import com.meterengine.event.dto.UnbilledEventsResponse.MetricCount;
import com.meterengine.event.dto.UnbilledEventsResponse.MetricCounts;
import com.meterengine.event.dto.UnbilledEventsResponse.TypeCount;
import com.meterengine.event.dto.UnbilledEventsResponse.UnmatchedType;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class UnbilledEventRepository implements UnbilledEventStore {
  private final JdbcTemplate jdbcTemplate;

  UnbilledEventRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @Override
  public UnmatchedType findUnmatchedTypes(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    List<TypeCount> counts =
        jdbcTemplate.query(
            """
            SELECT e.type, count(*) AS event_count FROM event e
            WHERE e.organization_id = ? AND e.environment_scope_id = ? AND e.occurred_at >= ? AND e.occurred_at < ?
              AND NOT EXISTS (SELECT 1 FROM billable_metric m WHERE m.organization_id = e.organization_id AND m.environment_scope_id = e.environment_scope_id AND m.event_type = e.type AND ((m.archived_at IS NULL AND m.active_from <= to_char(e.occurred_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM')) OR EXISTS (SELECT 1 FROM billable_metric_period p WHERE p.organization_id = m.organization_id AND p.environment_scope_id = m.environment_scope_id AND p.billable_metric_code = m.code AND p.active_from <= to_char(e.occurred_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM') AND p.active_until > to_char(e.occurred_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM'))))
            GROUP BY e.type ORDER BY event_count DESC, e.type
            """,
            (rs, rowNum) -> new TypeCount(rs.getString("type"), rs.getLong("event_count")),
            organizationId,
            BusinessEnvironmentContext.scopeId(),
            startAt,
            cutoffAt);
    return new UnmatchedType(
        counts.stream().mapToLong(TypeCount::eventCount).sum(), counts.stream().limit(20).toList());
  }

  @Override
  public MetricCounts findNonNumericValues(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    return metricCounts(
        organizationId,
        startAt,
        cutoffAt,
        "m.aggregation <> 'count' AND CASE WHEN m.aggregation = 'count_distinct' THEN"
            + " COALESCE(jsonb_typeof(e.properties -> m.target_property), 'null') NOT IN ('number',"
            + " 'string', 'boolean') ELSE jsonb_typeof(e.properties -> m.target_property) IS"
            + " DISTINCT FROM 'number' END");
  }

  @Override
  public MetricCounts findNegativeQuantities(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt) {
    return metricCounts(
        organizationId,
        startAt,
        cutoffAt,
        "m.aggregation NOT IN ('count', 'count_distinct') AND CASE WHEN jsonb_typeof(e.properties"
            + " -> m.target_property) = 'number' THEN (e.properties ->> m.target_property)::numeric"
            + " < 0 ELSE false END");
  }

  @Override
  public FutureTimestamp findFutureTimestamps(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime endAt, OffsetDateTime cutoffAt) {
    return jdbcTemplate.queryForObject(
        "SELECT count(*) AS event_count, min(occurred_at) AS earliest_occurred_at, max(occurred_at)"
            + " AS latest_occurred_at FROM event WHERE organization_id = ? AND environment_scope_id = ? AND occurred_at >= ? AND occurred_at < ? AND occurred_at"
            + " >= ?",
        (rs, rowNum) ->
            new FutureTimestamp(
                rs.getLong("event_count"),
                rs.getObject("earliest_occurred_at", OffsetDateTime.class),
                rs.getObject("latest_occurred_at", OffsetDateTime.class)),
        organizationId,
        BusinessEnvironmentContext.scopeId(),
        startAt,
        endAt,
        cutoffAt);
  }

  private MetricCounts metricCounts(
      UUID organizationId, OffsetDateTime startAt, OffsetDateTime cutoffAt, String condition) {
    String matched =
        " FROM event e JOIN billable_metric m ON"
            + " m.organization_id = e.organization_id AND m.environment_scope_id ="
            + " e.environment_scope_id AND m.event_type = e.type AND ((m.archived_at IS NULL"
            + " AND m.active_from <= to_char(e.occurred_at AT TIME ZONE 'Asia/Seoul',"
            + " 'YYYY-MM')) OR EXISTS (SELECT 1 FROM billable_metric_period p WHERE"
            + " p.organization_id = m.organization_id AND p.environment_scope_id ="
            + " m.environment_scope_id AND p.billable_metric_code = m.code AND p.active_from <="
            + " to_char(e.occurred_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM') AND p.active_until"
            + " > to_char(e.occurred_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM'))) WHERE"
            + " e.organization_id = ? AND e.environment_scope_id = ? AND"
            + " e.occurred_at >= ? AND e.occurred_at < ? AND ("
            + condition
            + ")";
    Object[] parameters = {organizationId, BusinessEnvironmentContext.scopeId(), startAt, cutoffAt};
    // 미터별 수와 서로 다른 이벤트 수를 같은 JOIN 한 번으로 센다. 빈 묶음 () 줄이 전체 합계다.
    List<GroupedCount> grouped =
        jdbcTemplate.query(
            "SELECT m.code, GROUPING(m.code) = 1 AS is_total, count(*) AS event_count,"
                + " count(DISTINCT e.transaction_id) AS distinct_event_count"
                + matched
                + " GROUP BY GROUPING SETS ((m.code), ()) ORDER BY m.code",
            (rs, rowNum) ->
                new GroupedCount(
                    rs.getString("code"),
                    rs.getBoolean("is_total"),
                    rs.getLong("event_count"),
                    rs.getLong("distinct_event_count")),
            parameters);
    long eventCount =
        grouped.stream()
            .filter(GroupedCount::total)
            .mapToLong(GroupedCount::distinctEventCount)
            .sum();
    List<MetricCount> counts =
        grouped.stream()
            .filter(count -> !count.total())
            .map(count -> new MetricCount(count.code(), count.eventCount()))
            .toList();
    return new MetricCounts(eventCount, counts);
  }

  private record GroupedCount(
      String code, boolean total, long eventCount, long distinctEventCount) {}
}
