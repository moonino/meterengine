package com.meterengine.event.repository;

import com.meterengine.event.dto.EventScope;
import java.time.Instant;
import java.util.Map;

// 두 저장소에 같은 이벤트가 들어갔는지 건수로 견줄 때 쓴다. 받은 시각은 수집 서버가 정해 두 저장소에 같은 값이 들어간다.
public interface ReceivedEventCounts {

  // 받은 시각이 receivedFrom 이상 receivedBefore 미만인 이벤트를 도입사의 환경마다 센다. 같은 이벤트는 한 번만 센다.
  Map<EventScope, Long> countByScope(Instant receivedFrom, Instant receivedBefore);
}
