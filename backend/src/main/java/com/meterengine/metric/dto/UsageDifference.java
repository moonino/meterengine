package com.meterengine.metric.dto;

import java.util.UUID;

// 두 곳에서 낸 집계가 갈린 줄 하나다. 기록해서 읽을 것이라 값은 글자로 둔다.
public record UsageDifference(
    UUID customerId, String dimensionValues, String primaryQuantities, String shadowQuantities) {}
