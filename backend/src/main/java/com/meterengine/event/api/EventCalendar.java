package com.meterengine.event.api;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// 이벤트가 언제 있었는지를 다른 도메인에 답한다. 달과 날짜는 한국 시각이고, 환경은 지금 요청의 환경이다.
public interface EventCalendar {

  // 이벤트가 있는 달을 최신부터 준다.
  List<String> months(UUID organizationId);

  // 날짜마다 이벤트를 센다. 이벤트가 없는 날은 결과에 없다.
  Map<LocalDate, Long> count(UUID organizationId, OffsetDateTime from, OffsetDateTime until);
}
