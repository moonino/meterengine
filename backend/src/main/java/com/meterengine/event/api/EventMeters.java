package com.meterengine.event.api;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

// 어떤 이벤트를 어느 미터가 세는지 과금 미터 도메인에 묻는다. 환경은 지금 요청의 환경이다.
public interface EventMeters {

  // 그 달에 쓰는 미터를 코드순으로 준다. 지금은 보관했어도 그 달에 썼으면 들어 있다.
  List<EventMeter> findActive(UUID organizationId, YearMonth month);
}
