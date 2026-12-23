package com.meterengine.event.dto;

// 두 저장소가 센 이벤트 수가 다른 도입사의 환경이다. 한쪽에 없으면 그쪽의 수는 0이다.
public record EventCountDifference(EventScope scope, long primaryCount, long shadowCount) {}
