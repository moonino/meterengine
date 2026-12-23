package com.meterengine.event.repository;

import com.meterengine.event.dto.EventBackfillProgress;
import com.meterengine.event.dto.EventTransactionKey;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EventBackfillProgressRepository {

  private static final String NOT_STARTED = "시작을 적지 않은 옮기기 작업의 진행을 읽었다";
  private static final int EXPECTED_ROWS = 1;

  private final JdbcTemplate jdbcTemplate;

  public EventBackfillProgressRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  // 적어 둔 줄이 있으면 그대로 둔다. 다시 돌 때 옮길 범위가 바뀌면 빠지는 이벤트가 생긴다.
  public void startIfAbsent(Instant receivedEndAt) {
    jdbcTemplate.update(
        "INSERT INTO event_backfill (received_end_at) VALUES (?) ON CONFLICT (id) DO NOTHING",
        OffsetDateTime.ofInstant(receivedEndAt, ZoneOffset.UTC));
  }

  public EventBackfillProgress find() {
    return jdbcTemplate
        .query(
            """
            SELECT received_end_at, last_organization_id, last_environment_scope_id,
                   last_transaction_id, read_count, inserted_count,
                   finished_at IS NOT NULL AS finished
            FROM event_backfill
            """,
            EventBackfillProgressRepository::progress)
        .stream()
        .findFirst()
        .orElseThrow(() -> new EmptyResultDataAccessException(NOT_STARTED, EXPECTED_ROWS));
  }

  public void advance(EventTransactionKey lastKey, int readCount, int insertedCount) {
    jdbcTemplate.update(
        """
        UPDATE event_backfill
        SET last_organization_id = ?, last_environment_scope_id = ?, last_transaction_id = ?,
            read_count = read_count + ?, inserted_count = inserted_count + ?, updated_at = now()
        """,
        lastKey.organizationId(),
        lastKey.environmentScopeId(),
        lastKey.transactionId(),
        readCount,
        insertedCount);
  }

  public void finish() {
    jdbcTemplate.update("UPDATE event_backfill SET finished_at = now(), updated_at = now()");
  }

  private static EventBackfillProgress progress(ResultSet resultSet, int rowNumber)
      throws SQLException {
    return new EventBackfillProgress(
        resultSet.getObject("received_end_at", OffsetDateTime.class).toInstant(),
        lastKey(resultSet),
        resultSet.getLong("read_count"),
        resultSet.getLong("inserted_count"),
        resultSet.getBoolean("finished"));
  }

  private static Optional<EventTransactionKey> lastKey(ResultSet resultSet) throws SQLException {
    String lastTransactionId = resultSet.getString("last_transaction_id");
    if (lastTransactionId == null) {
      return Optional.empty();
    }
    return Optional.of(
        new EventTransactionKey(
            resultSet.getObject("last_organization_id", UUID.class),
            resultSet.getObject("last_environment_scope_id", UUID.class),
            lastTransactionId));
  }
}
