package com.meterengine.event.repository;

import com.meterengine.event.dto.EventTransactionKey;
import java.util.List;

// 중복 확인 창이다. 저장한 이벤트의 번호를 창의 크기만큼만 기억해, 다시 온 번호를 저장 전에 가려낸다.
// 창보다 늦게 다시 온 번호는 가려내지 못한다. 그 중복은 저장소가 같은 번호를 합쳐서 거른다.
public interface DuplicateWindow {

  List<EventTransactionKey> findRemembered(List<EventTransactionKey> transactionKeys);

  // 이미 기억한 번호는 처음 기억한 때부터 창을 센다.
  void remember(List<EventTransactionKey> transactionKeys);
}
