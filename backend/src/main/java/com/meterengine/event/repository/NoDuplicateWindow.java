package com.meterengine.event.repository;

import com.meterengine.event.dto.EventTransactionKey;
import java.util.List;

// 창을 두지 않을 때 쓴다. 아무 번호도 기억하지 않아 중복은 저장소만 가린다.
public class NoDuplicateWindow implements DuplicateWindow {

  @Override
  public List<EventTransactionKey> findRemembered(List<EventTransactionKey> transactionKeys) {
    return List.of();
  }

  @Override
  public void remember(List<EventTransactionKey> transactionKeys) {}
}
