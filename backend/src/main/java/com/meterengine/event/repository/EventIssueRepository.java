package com.meterengine.event.repository;

import com.meterengine.event.api.UsagePriceDiagnostics.UnpricedGroup;
import com.meterengine.event.dto.EventIssueResponse;
import com.meterengine.event.dto.EventIssuesResponse.Summary;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class EventIssueRepository implements EventIssueStore {
  private final JdbcTemplate jdbcTemplate;
  private final JsonMapper jsonMapper;

  public EventIssueRepository(JdbcTemplate jdbcTemplate, JsonMapper jsonMapper) {
    this.jdbcTemplate = jdbcTemplate;
    this.jsonMapper = jsonMapper;
  }

  @Override
  public IssuePage search(IssueQuery query, List<UnpricedGroup> unpricedGroups) {
    List<Object> parameters = new ArrayList<>();
    parameters.add(query.organizationId());
    parameters.add(BusinessEnvironmentContext.scopeId());
    parameters.add(query.startAt());
    parameters.add(query.cutoffAt());
    StringBuilder filters = new StringBuilder();
    if (query.customerId() != null) {
      filters.append(" AND e.customer_id = ?");
      parameters.add(query.customerId());
    }
    if (query.hasText()) {
      filters.append(
          " AND (position(lower(?) in lower(e.transaction_id)) > 0 OR position(lower(?) in"
              + " lower(c.name)) > 0 OR position(lower(?) in lower(coalesce(c.external_id, ''))) >"
              + " 0)");
      parameters.add(query.text());
      parameters.add(query.text());
      parameters.add(query.text());
    }
    parameters.add(query.organizationId());
    parameters.add(BusinessEnvironmentContext.scopeId());
    parameters.add(query.month().toString());
    parameters.add(query.month().toString());
    parameters.add(query.month().toString());
    parameters.add(unpricedJson(unpricedGroups));
    String eligible =
        "(m.aggregation = 'count' OR (m.aggregation = 'count_distinct' AND"
            + " coalesce(jsonb_typeof(e.properties -> m.target_property), 'null') IN ('number',"
            + " 'string', 'boolean')) OR (m.aggregation NOT IN ('count', 'count_distinct') AND"
            + " jsonb_typeof(e.properties -> m.target_property) = 'number'))";
    String cte =
        """
        WITH selected_events AS (
          SELECT e.*, c.name AS customer_name FROM event e
          JOIN customer c ON c.organization_id = e.organization_id AND c.environment_scope_id = e.environment_scope_id AND c.id = e.customer_id
          WHERE e.organization_id = ? AND e.environment_scope_id = ?
            AND e.occurred_at >= ? AND e.occurred_at < ?
        """
            + filters
            + """
            ), active_metrics AS (
              SELECT m.* FROM billable_metric m WHERE m.organization_id = ? AND m.environment_scope_id = ? AND (
                (m.archived_at IS NULL AND m.active_from <= ?)
                OR EXISTS (SELECT 1 FROM billable_metric_period p
                  WHERE p.organization_id = m.organization_id AND p.environment_scope_id = m.environment_scope_id AND p.billable_metric_code = m.code
                    AND p.active_from <= ? AND p.active_until > ?))
            ), unpriced_groups AS (
              SELECT * FROM jsonb_to_recordset(?::jsonb)
                AS g(customer_id UUID, billable_metric_code TEXT, dimension_values JSONB)
            ), issues AS (
              SELECT e.transaction_id, e.customer_id, e.customer_name, e.type, e.occurred_at, e.received_at,
                'unknown_event_type'::text AS reason, NULL::text AS billable_metric_code,
                NULL::text AS target_property, false AS negative_quantity, false AS finalized
              FROM selected_events e WHERE NOT EXISTS (SELECT 1 FROM active_metrics m WHERE m.event_type = e.type)
              UNION ALL
              SELECT e.transaction_id, e.customer_id, e.customer_name, e.type, e.occurred_at, e.received_at,
                'invalid_target_property'::text, m.code, m.target_property, false, false
              FROM selected_events e JOIN active_metrics m ON m.event_type = e.type
              WHERE NOT coalesce(
            """
            + eligible
            + """
              , false)
              UNION ALL
              SELECT e.transaction_id, e.customer_id, e.customer_name, e.type, e.occurred_at, e.received_at,
                'unpriced_usage'::text, m.code, m.target_property,
                CASE WHEN m.aggregation NOT IN ('count', 'count_distinct')
                  AND jsonb_typeof(e.properties -> m.target_property) = 'number'
                  THEN (e.properties ->> m.target_property)::numeric < 0 ELSE false END,
                EXISTS (SELECT 1 FROM invoice i WHERE i.organization_id = e.organization_id
                  AND i.environment_scope_id = e.environment_scope_id AND i.customer_id = e.customer_id
                  AND i.period = to_char(e.occurred_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM'))
              FROM selected_events e JOIN active_metrics m ON m.event_type = e.type
              JOIN unpriced_groups g ON g.customer_id = e.customer_id AND g.billable_metric_code = m.code
                AND g.dimension_values = coalesce((SELECT jsonb_object_agg(dimension_key, e.properties -> dimension_key)
                  FROM unnest(m.dimension_properties) dimensions(dimension_key)), '{}'::jsonb)
              WHERE
            """
            + eligible
            + """
            )
            """;
    String reasonWhere = query.reason() == null ? "" : " WHERE reason = ?";
    if (query.reason() != null) parameters.add(query.reason());
    parameters.add(query.size());
    parameters.add(query.skippedRows());
    // 건수 한 행에 페이지를 붙여 selected_events를 한 번만 만들고, 페이지가 비어도 건수를 받는다
    return jdbcTemplate.query(
        cte
            + ", filtered AS (SELECT * FROM issues"
            + reasonWhere
            + "), page AS (SELECT * FROM filtered ORDER BY "
            + order("")
            + " LIMIT ? OFFSET ?)"
            + " SELECT s.*, p.* FROM (SELECT"
            + " count(*) FILTER (WHERE reason = 'unknown_event_type') AS unknown_event_type_count,"
            + " count(*) FILTER (WHERE reason = 'invalid_target_property') AS"
            + " invalid_target_property_count,"
            + " count(*) FILTER (WHERE reason = 'unpriced_usage') AS unpriced_usage_count"
            + " FROM filtered) s LEFT JOIN page p ON true ORDER BY "
            + order("p."),
        rs -> {
          Summary summary = null;
          List<EventIssueResponse> rows = new ArrayList<>();
          while (rs.next()) {
            if (summary == null)
              summary =
                  new Summary(
                      rs.getLong("unknown_event_type_count"),
                      rs.getLong("invalid_target_property_count"),
                      rs.getLong("unpriced_usage_count"));
            if (rs.getString("transaction_id") != null) rows.add(row(rs, rows.size()));
          }
          return new IssuePage(rows, summary);
        },
        parameters.toArray());
  }

  private String unpricedJson(List<UnpricedGroup> unpricedGroups) {
    return jsonMapper.writeValueAsString(
        unpricedGroups.stream()
            .map(
                group ->
                    Map.of(
                        "customer_id",
                        group.customerId().toString(),
                        "billable_metric_code",
                        group.billableMetricCode(),
                        "dimension_values",
                        group.valueByDimension()))
            .toList());
  }

  private static String order(String alias) {
    return alias
        + "occurred_at DESC, "
        + alias
        + "transaction_id COLLATE \"C\", "
        + alias
        + "billable_metric_code COLLATE \"C\" NULLS FIRST, "
        + alias
        + "reason";
  }

  private static EventIssueResponse row(ResultSet rs, int index) throws SQLException {
    String reason = rs.getString("reason");
    String hint =
        switch (reason) {
          case "unknown_event_type" -> EventIssueHint.unknownEventType();
          case "invalid_target_property" -> EventIssueHint.invalidTargetProperty();
          default ->
              rs.getBoolean("finalized")
                  ? EventIssueHint.unpricedUsageAfterInvoice()
                  : EventIssueHint.unpricedUsage();
        };
    return new EventIssueResponse(
        rs.getString("transaction_id"),
        rs.getObject("customer_id", UUID.class),
        rs.getString("customer_name"),
        rs.getString("type"),
        rs.getObject("occurred_at", OffsetDateTime.class),
        rs.getObject("received_at", OffsetDateTime.class),
        reason,
        rs.getString("billable_metric_code"),
        rs.getString("target_property"),
        hint,
        rs.getBoolean("negative_quantity"));
  }
}
