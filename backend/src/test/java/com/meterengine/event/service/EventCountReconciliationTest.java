package com.meterengine.event.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.event.dto.EventCountComparison;
import com.meterengine.event.dto.EventCountDifference;
import com.meterengine.event.dto.EventScope;
import com.meterengine.event.repository.ReceivedEventCounts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EventCountReconciliationTest {

  private static final Instant RECEIVED_FROM = Instant.parse("2026-12-10T00:00:00Z");
  private static final Instant RECEIVED_BEFORE = Instant.parse("2026-12-11T00:00:00Z");
  private static final EventScope SCOPE = new EventScope(UUID.randomUUID(), UUID.randomUUID());
  private static final EventScope ANOTHER_SCOPE =
      new EventScope(UUID.randomUUID(), UUID.randomUUID());

  @Test
  void 두_저장소의_수가_같으면_다른_곳이_없다() {
    EventCountComparison comparison =
        compare(Map.of(SCOPE, 3L, ANOTHER_SCOPE, 5L), Map.of(SCOPE, 3L, ANOTHER_SCOPE, 5L));

    assertThat(comparison.differences()).isEmpty();
  }

  @Test
  void 수가_다른_도입사의_환경을_두_수와_함께_돌려준다() {
    EventCountComparison comparison =
        compare(Map.of(SCOPE, 3L, ANOTHER_SCOPE, 5L), Map.of(SCOPE, 3L, ANOTHER_SCOPE, 4L));

    assertThat(comparison.differences())
        .containsExactly(new EventCountDifference(ANOTHER_SCOPE, 5L, 4L));
  }

  @Test
  void 기준_저장소에만_있으면_견주는_저장소의_수를_0으로_돌려준다() {
    EventCountComparison comparison = compare(Map.of(SCOPE, 3L), Map.of());

    assertThat(comparison.differences()).containsExactly(new EventCountDifference(SCOPE, 3L, 0L));
  }

  @Test
  void 견주는_저장소에만_있으면_기준_저장소의_수를_0으로_돌려준다() {
    EventCountComparison comparison = compare(Map.of(), Map.of(SCOPE, 2L));

    assertThat(comparison.differences()).containsExactly(new EventCountDifference(SCOPE, 0L, 2L));
  }

  @Test
  void 견준_곳의_수는_어느_한쪽에라도_있는_도입사_환경의_수다() {
    EventCountComparison comparison = compare(Map.of(SCOPE, 3L), Map.of(ANOTHER_SCOPE, 2L));

    assertThat(comparison.comparedScopes()).isEqualTo(2);
  }

  @Test
  void 두_저장소에_같은_구간을_묻는다() {
    List<Instant> asked = new ArrayList<>();
    ReceivedEventCounts recording =
        (receivedFrom, receivedBefore) -> {
          asked.add(receivedFrom);
          asked.add(receivedBefore);
          return Map.of();
        };

    new EventCountReconciliation(recording, recording).compare(RECEIVED_FROM, RECEIVED_BEFORE);

    assertThat(asked)
        .containsExactly(RECEIVED_FROM, RECEIVED_BEFORE, RECEIVED_FROM, RECEIVED_BEFORE);
  }

  private static EventCountComparison compare(
      Map<EventScope, Long> primaryCounts, Map<EventScope, Long> shadowCounts) {
    return new EventCountReconciliation(
            (receivedFrom, receivedBefore) -> primaryCounts,
            (receivedFrom, receivedBefore) -> shadowCounts)
        .compare(RECEIVED_FROM, RECEIVED_BEFORE);
  }
}
