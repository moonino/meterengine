package com.meterengine.metric.repository;

import com.meterengine.event.api.EventMeter;
import com.meterengine.event.api.EventMeters;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EventMeterRepository implements EventMeters {

  private final JdbcTemplate jdbcTemplate;

  EventMeterRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @Override
  public List<EventMeter> findActive(UUID organizationId, YearMonth month) {
    return jdbcTemplate.query(
        """
        SELECT m.code, m.event_type, m.aggregation, m.target_property, m.dimension_properties
        FROM billable_metric m
        WHERE m.organization_id = ? AND m.environment_scope_id = ?
          AND ((m.archived_at IS NULL AND m.active_from <= ?)
            OR EXISTS (
              SELECT 1 FROM billable_metric_period p
              WHERE p.organization_id = m.organization_id
                AND p.environment_scope_id = m.environment_scope_id
                AND p.billable_metric_code = m.code
                AND p.active_from <= ? AND p.active_until > ?))
        ORDER BY m.code
        """,
        (rs, rowNum) ->
            new EventMeter(
                rs.getString("code"),
                rs.getString("event_type"),
                rs.getString("aggregation"),
                rs.getString("target_property"),
                List.of((String[]) rs.getArray("dimension_properties").getArray())),
        organizationId,
        BusinessEnvironmentContext.scopeId(),
        month.toString(),
        month.toString(),
        month.toString());
  }
}
