package com.meterengine.event.repository;

import com.meterengine.event.dto.Event;
import com.meterengine.event.service.EventSearch;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

// 저장한 이벤트를 화면과 내보내기에 돌려준다. 환경은 지금 요청의 환경이다.
public interface EventReadStore {

  long count(UUID organizationId, UUID customerId, String type, EventSearch search);

  List<Event> findPage(
      UUID organizationId, UUID customerId, String type, EventSearch search, int page, int size);

  // 원본 속성을 싣지 않는 내보내기는 큰 JSON을 메모리에 올리지 않도록 그 열을 읽지 않는다.
  List<Event> findPageWithoutProperties(
      UUID organizationId, UUID customerId, String type, EventSearch search, int page, int size);

  long sumPropertiesBytes(UUID organizationId, UUID customerId, String type, EventSearch search);

  List<String> findTypes(UUID organizationId, UUID customerId, EventSearch search);

  List<String> findMonths(UUID organizationId);

  // 날짜는 한국 시각이다. 이벤트가 없는 날은 결과에 없다.
  Map<LocalDate, Long> countByDate(UUID organizationId, OffsetDateTime from, OffsetDateTime until);

  boolean existsWithType(UUID organizationId, String type);

  boolean existsWithNumericProperty(UUID organizationId, String type, String property);

  Optional<Event> find(UUID organizationId, String transactionId);
}
