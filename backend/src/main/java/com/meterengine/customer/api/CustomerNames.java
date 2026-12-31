package com.meterengine.customer.api;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

// 고객을 저장소 밖의 데이터와 합쳐 보여 줄 때 쓴다. 환경은 지금 요청의 환경이다.
public interface CustomerNames {

  List<CustomerName> findByIds(UUID organizationId, Collection<UUID> customerIds);

  // 이름이나 외부 번호에 글자가 든 고객을 대소문자를 가리지 않고 찾는다.
  List<UUID> findIdsContaining(UUID organizationId, String text);

  List<CustomerName> findAllInNameOrder(UUID organizationId);
}
