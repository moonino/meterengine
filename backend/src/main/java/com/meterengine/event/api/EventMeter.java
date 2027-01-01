package com.meterengine.event.api;

import java.util.List;

// 이벤트를 세는 과금 미터에서 이벤트 쪽이 알아야 하는 것이다. 건수만 세는 미터는 targetProperty가 null이다.
public record EventMeter(
    String code,
    String eventType,
    String aggregation,
    String targetProperty,
    List<String> dimensionProperties) {}
