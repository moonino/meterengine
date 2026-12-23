package com.meterengine.event.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EventStoreStageRepository {

  private final JdbcTemplate jdbcTemplate;

  public EventStoreStageRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  public EventStoreStage find() {
    return EventStoreStage.of(
        jdbcTemplate.queryForObject("SELECT stage FROM event_store_transition", Integer.class));
  }
}
