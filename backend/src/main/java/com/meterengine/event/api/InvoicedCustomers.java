package com.meterengine.event.api;

import java.time.YearMonth;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;

// 어느 고객에게 그 달 인보이스를 이미 발행했는지 인보이스 도메인에 묻는다. 환경은 지금 요청의 환경이다.
public interface InvoicedCustomers {

  Set<UUID> findInvoiced(UUID organizationId, YearMonth month, Collection<UUID> customerIds);
}
