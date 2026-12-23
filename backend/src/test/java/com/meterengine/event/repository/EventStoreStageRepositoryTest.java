package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.meterengine.TestcontainersConfiguration;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class EventStoreStageRepositoryTest {

  @Autowired private EventStoreStageRepository eventStoreStageRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  void 새_DB의_단계는_전환_전이다() {
    assertThat(eventStoreStageRepository.find()).isEqualTo(EventStoreStage.BEFORE_TRANSITION);
  }

  @Test
  void 표의_값을_바꾸면_바뀐_단계를_읽는다() {
    jdbcTemplate.update("UPDATE event_store_transition SET stage = 1, changed_at = now()");

    assertThat(eventStoreStageRepository.find()).isEqualTo(EventStoreStage.DUAL_WRITE);
  }

  @Test
  void 단계를_바꾼_시각을_읽는다() {
    OffsetDateTime changedAt = OffsetDateTime.parse("2026-12-24T09:00:00.123456+09:00");
    jdbcTemplate.update("UPDATE event_store_transition SET stage = 1, changed_at = ?", changedAt);

    assertThat(eventStoreStageRepository.findChangedAt()).isEqualTo(changedAt.toInstant());
  }

  @Test
  void 단계를_적는_줄은_하나만_둘_수_있다() {
    assertThatThrownBy(
            () ->
                jdbcTemplate.update("INSERT INTO event_store_transition (id, stage) VALUES (2, 0)"))
        .isInstanceOf(DataIntegrityViolationException.class);
  }
}
