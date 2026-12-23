package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.dto.EventBackfillProgress;
import com.meterengine.event.dto.EventTransactionKey;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class EventBackfillProgressRepositoryTest {

  private static final Instant RECEIVED_END_AT = Instant.parse("2026-12-24T01:00:00Z");
  private static final Instant LATER = Instant.parse("2026-12-25T01:00:00Z");
  private static final EventTransactionKey LAST_KEY =
      new EventTransactionKey(UUID.randomUUID(), UUID.randomUUID(), "tx-500");

  @Autowired private EventBackfillProgressRepository eventBackfillProgressRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  void 처음_시작하면_받은_시각의_끝을_적고_맨_앞에서_시작한다() {
    eventBackfillProgressRepository.startIfAbsent(RECEIVED_END_AT);

    assertThat(eventBackfillProgressRepository.find())
        .isEqualTo(EventBackfillProgress.notStarted(RECEIVED_END_AT));
  }

  @Test
  void 다시_시작해도_적어_둔_끝과_자리는_바뀌지_않는다() {
    eventBackfillProgressRepository.startIfAbsent(RECEIVED_END_AT);
    eventBackfillProgressRepository.advance(LAST_KEY, 500, 480);

    eventBackfillProgressRepository.startIfAbsent(LATER);

    EventBackfillProgress resumed = eventBackfillProgressRepository.find();
    assertThat(resumed.receivedEndAt()).isEqualTo(RECEIVED_END_AT);
    assertThat(resumed.lastKey()).contains(LAST_KEY);
  }

  @Test
  void 묶음을_옮길_때마다_읽은_건수와_넣은_건수를_더한다() {
    eventBackfillProgressRepository.startIfAbsent(RECEIVED_END_AT);
    eventBackfillProgressRepository.advance(LAST_KEY, 500, 480);
    eventBackfillProgressRepository.advance(LAST_KEY, 300, 300);

    EventBackfillProgress progress = eventBackfillProgressRepository.find();

    assertThat(progress.readCount()).isEqualTo(800);
    assertThat(progress.insertedCount()).isEqualTo(780);
  }

  @Test
  void 끝났다고_적으면_끝난_것으로_읽는다() {
    eventBackfillProgressRepository.startIfAbsent(RECEIVED_END_AT);

    eventBackfillProgressRepository.finish();

    assertThat(eventBackfillProgressRepository.find().finished()).isTrue();
  }

  @Test
  void 시작을_적지_않은_작업의_진행은_읽을_수_없다() {
    assertThatThrownBy(() -> eventBackfillProgressRepository.find())
        .isInstanceOf(EmptyResultDataAccessException.class)
        .hasMessageContaining("시작을 적지 않은");
  }

  @Test
  void 진행을_적는_줄은_하나만_둘_수_있다() {
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "INSERT INTO event_backfill (id, received_end_at) VALUES (2, now())"))
        .isInstanceOf(DataIntegrityViolationException.class);
  }
}
