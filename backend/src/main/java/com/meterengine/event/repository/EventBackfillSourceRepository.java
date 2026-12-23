package com.meterengine.event.repository;

import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventTransactionKey;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

// 이미 쌓인 이벤트를 다른 저장소로 옮기려고 PostgreSQL에서 기본 키 차례로 읽는다.
// 키 차례는 기본 키 인덱스를 그대로 타고, 마지막 키만 알면 멈춘 자리에서 이어 읽을 수 있다.
@Repository
public class EventBackfillSourceRepository {

  private static final String EVENT_COLUMNS =
      """
      SELECT organization_id, environment_id, transaction_id, customer_id, type,
             properties::text AS properties, occurred_at, received_at, request_id, actor_type, actor_id
      FROM event
      WHERE received_at < ?
      """;
  private static final String AFTER_KEY =
      " AND (organization_id, environment_scope_id, transaction_id) > (?, ?, ?)";
  private static final String IN_KEY_ORDER =
      " ORDER BY organization_id, environment_scope_id, transaction_id LIMIT ?";
  // 옮길 때는 속성을 풀어 보지 않는다. 저장소는 EventMessageInsertion의 JSON 글자만 쓴다.
  private static final Map<String, Object> PROPERTIES_NOT_PARSED = Map.of();

  private final JdbcTemplate jdbcTemplate;

  public EventBackfillSourceRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  public List<EventMessageInsertion> findPageAfter(
      Optional<EventTransactionKey> lastKey, Instant receivedEndAt, int pageSize) {
    List<Object> parameters = new ArrayList<>();
    parameters.add(OffsetDateTime.ofInstant(receivedEndAt, ZoneOffset.UTC));
    lastKey.ifPresent(
        key ->
            parameters.addAll(
                List.of(key.organizationId(), key.environmentScopeId(), key.transactionId())));
    parameters.add(pageSize);
    return jdbcTemplate.query(
        EVENT_COLUMNS + (lastKey.isPresent() ? AFTER_KEY : "") + IN_KEY_ORDER,
        EventBackfillSourceRepository::insertion,
        parameters.toArray());
  }

  private static EventMessageInsertion insertion(ResultSet resultSet, int rowNumber)
      throws SQLException {
    EventIngestMessage message =
        new EventIngestMessage(
            EventIngestMessage.CURRENT_SCHEMA_VERSION,
            resultSet.getObject("organization_id", UUID.class),
            resultSet.getObject("environment_id", UUID.class),
            resultSet.getString("transaction_id"),
            resultSet.getObject("customer_id", UUID.class),
            resultSet.getString("type"),
            PROPERTIES_NOT_PARSED,
            resultSet.getObject("occurred_at", OffsetDateTime.class),
            resultSet.getObject("received_at", OffsetDateTime.class).toInstant(),
            resultSet.getObject("request_id", UUID.class),
            resultSet.getString("actor_type"),
            resultSet.getObject("actor_id", UUID.class));
    return new EventMessageInsertion(message, resultSet.getString("properties"));
  }
}
