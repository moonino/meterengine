package com.meterengine.event.dto;

import java.util.List;

// 한 구간의 이벤트 수를 두 저장소에서 견준 결과다.
public record EventCountComparison(int comparedScopes, List<EventCountDifference> differences) {}
