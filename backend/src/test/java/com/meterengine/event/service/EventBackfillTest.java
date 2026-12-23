package com.meterengine.event.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.meterengine.TestClock;
import com.meterengine.TestEvents;
import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.dto.EventBackfillProgress;
import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.event.repository.EventBackfillProgressRepository;
import com.meterengine.event.repository.EventBackfillSourceRepository;
import com.meterengine.event.repository.EventStore;
import com.meterengine.event.repository.EventStoreStageRepository;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// event는 지울 수 없는 표라 다른 시험이 남긴 행도 함께 옮겨진다. 이 시험이 넣은 이벤트의 키로만 확인한다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class EventBackfillTest {

  private static final UUID NO_ENVIRONMENT = null;
  private static final int ONE_EVENT_PER_BATCH = 1;
  private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-24T10:00:00+09:00");
  private static final OffsetDateTime RECEIVED_AT = NOW.minusDays(1);
  private static final OffsetDateTime DUAL_WRITE_STARTED_AT = NOW.minusHours(1);

  @Autowired private EventBackfillSourceRepository eventBackfillSourceRepository;
  @Autowired private EventBackfillProgressRepository eventBackfillProgressRepository;
  @Autowired private EventStoreStageRepository eventStoreStageRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private final TestClock clock = new TestClock();
  private final RecordingEventStore destination = new RecordingEventStore();
  private final List<String> pauses = new ArrayList<>();
  private UUID organizationId;
  private UUID customerId;

  @BeforeEach
  void startDualWriteAndCreateCustomer() {
    clock.fix(NOW);
    changeStage(1, DUAL_WRITE_STARTED_AT);
    organizationId =
        jdbcTemplate.queryForObject(
            "INSERT INTO organization (name) VALUES ('도입사') RETURNING id", UUID.class);
    customerId =
        jdbcTemplate.queryForObject(
            "INSERT INTO customer (organization_id, name) VALUES (?, '고객') RETURNING id",
            UUID.class,
            organizationId);
  }

  @Test
  void 시작하기_전에_받은_이벤트를_모두_옮긴다() {
    store("tx-1", RECEIVED_AT);
    store("tx-2", RECEIVED_AT);
    store("tx-3", RECEIVED_AT);

    eventBackfill(2).run();

    assertThat(destination.stored).contains(keyOf("tx-1"), keyOf("tx-2"), keyOf("tx-3"));
  }

  @Test
  void 시작한_뒤에_받은_이벤트는_옮기지_않는다() {
    store("tx-1", NOW.plusSeconds(1));

    eventBackfill(2).run();

    assertThat(destination.stored).doesNotContain(keyOf("tx-1"));
  }

  @Test
  void 한_번에_묶음_크기보다_많이_넣지_않는다() {
    store("tx-1", RECEIVED_AT);
    store("tx-2", RECEIVED_AT);
    store("tx-3", RECEIVED_AT);

    eventBackfill(2).run();

    assertThat(destination.offeredBatches)
        .allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(2));
  }

  @Test
  void 다_옮기면_끝났다고_적는다() {
    store("tx-1", RECEIVED_AT);

    eventBackfill(2).run();

    assertThat(eventBackfillProgressRepository.find().finished()).isTrue();
  }

  @Test
  void 끝난_뒤에_다시_돌리면_아무것도_넣지_않는다() {
    store("tx-1", RECEIVED_AT);
    eventBackfill(2).run();
    destination.offeredBatches.clear();

    eventBackfill(2).run();

    assertThat(destination.offeredBatches).isEmpty();
  }

  @Test
  void 넣다가_실패하면_끝났다고_적지_않는다() {
    store("tx-1", RECEIVED_AT);
    destination.failOnceAt(keyOf("tx-1"));

    assertThatThrownBy(() -> eventBackfill(ONE_EVENT_PER_BATCH).run())
        .isInstanceOf(DataAccessResourceFailureException.class);

    assertThat(eventBackfillProgressRepository.find().finished()).isFalse();
  }

  @Test
  void 실패한_뒤_다시_돌리면_실패한_묶음부터_이어서_옮긴다() {
    store("tx-1", RECEIVED_AT);
    store("tx-2", RECEIVED_AT);
    destination.failOnceAt(keyOf("tx-2"));
    assertThatThrownBy(() -> eventBackfill(ONE_EVENT_PER_BATCH).run())
        .isInstanceOf(DataAccessResourceFailureException.class);

    eventBackfill(ONE_EVENT_PER_BATCH).run();

    assertThat(destination.stored).contains(keyOf("tx-1"), keyOf("tx-2"));
    assertThat(destination.timesOffered(keyOf("tx-1"))).isEqualTo(1);
  }

  @Test
  void 이미_있던_이벤트는_넣은_건수에_세지_않는다() {
    store("tx-1", RECEIVED_AT);
    destination.stored.add(keyOf("tx-1"));

    eventBackfill(2).run();

    EventBackfillProgress progress = eventBackfillProgressRepository.find();
    assertThat(progress.readCount() - progress.insertedCount()).isEqualTo(1);
  }

  @Test
  void 묶음을_넣을_때마다_쉰다() {
    store("tx-1", RECEIVED_AT);
    store("tx-2", RECEIVED_AT);

    eventBackfill(ONE_EVENT_PER_BATCH).run();

    assertThat(pauses).hasSameSizeAs(destination.offeredBatches);
  }

  @Test
  void 이중_쓰기가_꺼져_있으면_시작하지_않는다() {
    changeStage(0, DUAL_WRITE_STARTED_AT);
    store("tx-1", RECEIVED_AT);

    assertThatThrownBy(() -> eventBackfill(2).run())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("이중 쓰기");
    assertThat(destination.offeredBatches).isEmpty();
  }

  @Test
  void 이중_쓰기를_켠_직후에는_시작하지_않는다() {
    changeStage(1, NOW.minusSeconds(5));
    store("tx-1", RECEIVED_AT);

    assertThatThrownBy(() -> eventBackfill(2).run())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("지나지 않았다");
    assertThat(destination.offeredBatches).isEmpty();
  }

  private EventBackfill eventBackfill(int batchSize) {
    return new EventBackfill(
        eventBackfillSourceRepository,
        destination,
        eventBackfillProgressRepository,
        eventStoreStageRepository,
        () -> pauses.add("쉼"),
        clock,
        batchSize);
  }

  private void changeStage(int stage, OffsetDateTime changedAt) {
    jdbcTemplate.update(
        "UPDATE event_store_transition SET stage = ?, changed_at = ?", stage, changedAt);
  }

  private void store(String transactionId, OffsetDateTime receivedAt) {
    TestEvents.insert(
        jdbcTemplate,
        organizationId,
        transactionId,
        customerId,
        "llm_request",
        "{}",
        RECEIVED_AT,
        receivedAt);
  }

  private EventTransactionKey keyOf(String transactionId) {
    return new EventTransactionKey(
        organizationId, BusinessEnvironmentContext.scopeId(NO_ENVIRONMENT), transactionId);
  }

  // 받은 묶음을 기억하는 저장소다. 정한 이벤트가 든 묶음에서 한 번 던지게 할 수 있다.
  private static class RecordingEventStore implements EventStore {

    private final Set<EventTransactionKey> stored = new HashSet<>();
    private final List<List<EventTransactionKey>> offeredBatches = new ArrayList<>();
    private final Set<EventTransactionKey> failingKeys = new HashSet<>();

    void failOnceAt(EventTransactionKey key) {
      failingKeys.add(key);
    }

    long timesOffered(EventTransactionKey key) {
      return offeredBatches.stream().filter(batch -> batch.contains(key)).count();
    }

    @Override
    public List<EventTransactionKey> findExistingTransactionKeys(
        List<EventTransactionKey> transactionKeys) {
      return transactionKeys.stream().filter(stored::contains).toList();
    }

    @Override
    public List<EventTransactionKey> insertAllMessagesIfAbsent(
        List<EventMessageInsertion> insertions) {
      List<EventTransactionKey> keys =
          insertions.stream()
              .map(insertion -> EventTransactionKey.of(insertion.message()))
              .toList();
      offeredBatches.add(keys);
      if (failingKeys.removeIf(keys::contains)) {
        throw new DataAccessResourceFailureException("ClickHouse event에 넣기 실패");
      }
      return keys.stream().filter(stored::add).toList();
    }
  }
}
