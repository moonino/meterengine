package com.meterengine.event.repository;

import com.meterengine.event.dto.EventMessageInsertion;
import com.meterengine.event.dto.EventTransactionKey;
import java.util.List;

// 컨슈머가 이벤트를 넣는 저장소다. 저장하는 곳을 옮길 때 구현을 바꿔 끼운다.
public interface EventStore {

  List<EventTransactionKey> findExistingTransactionKeys(List<EventTransactionKey> transactionKeys);

  // 이미 있는 이벤트는 다시 넣지 않는다. 이번에 넣은 이벤트의 키만 돌려준다.
  List<EventTransactionKey> insertAllMessagesIfAbsent(List<EventMessageInsertion> insertions);
}
