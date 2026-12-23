package com.meterengine.event.dto;

import java.util.UUID;

// 이벤트가 속한 도입사의 환경이다. transaction_id가 겹치지 않는 범위와 같다.
public record EventScope(UUID organizationId, UUID environmentScopeId) {}
