package com.meterengine.event.api;

// 이벤트 저장소를 옮기는 단계 가운데 다른 도메인이 알아야 하는 것만 답한다.
public interface EventStoreTransition {

  // 받은 이벤트를 PostgreSQL과 ClickHouse에 함께 쓰는 단계인가.
  boolean writesToClickHouse();

  // 응답하지 않는 저장소에서도 같은 조회를 내어 견주는 단계인가.
  boolean shadowsReads();

  // 사용량을 ClickHouse의 값으로 응답하는 단계인가.
  boolean readsFromClickHouse();
}
