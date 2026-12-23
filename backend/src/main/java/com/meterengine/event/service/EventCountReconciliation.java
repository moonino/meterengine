package com.meterengine.event.service;

import com.meterengine.event.dto.EventCountComparison;
import com.meterengine.event.dto.EventCountDifference;
import com.meterengine.event.dto.EventScope;
import com.meterengine.event.repository.ReceivedEventCounts;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 이중 쓰기 기간에 두 저장소에 같은 이벤트가 들어갔는지 건수로 견준다. 기준은 응답에 쓰는 저장소다.
public class EventCountReconciliation {

  private static final long ABSENT = 0L;

  private final ReceivedEventCounts primary;
  private final ReceivedEventCounts shadow;

  public EventCountReconciliation(ReceivedEventCounts primary, ReceivedEventCounts shadow) {
    this.primary = primary;
    this.shadow = shadow;
  }

  public EventCountComparison compare(Instant receivedFrom, Instant receivedBefore) {
    Map<EventScope, Long> primaryCounts = primary.countByScope(receivedFrom, receivedBefore);
    Map<EventScope, Long> shadowCounts = shadow.countByScope(receivedFrom, receivedBefore);
    Set<EventScope> scopes = new HashSet<>(primaryCounts.keySet());
    scopes.addAll(shadowCounts.keySet());
    List<EventCountDifference> differences =
        scopes.stream()
            .map(
                scope ->
                    new EventCountDifference(
                        scope,
                        primaryCounts.getOrDefault(scope, ABSENT),
                        shadowCounts.getOrDefault(scope, ABSENT)))
            .filter(counts -> counts.primaryCount() != counts.shadowCount())
            .toList();
    return new EventCountComparison(scopes.size(), differences);
  }
}
