package com.meterengine.metric.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

// 지표 하나를 집계한 결과다. 고객마다의 전체와, 고객마다 속성 값 조합별로 나눈 것을 함께 담는다.
public record AggregatedQuantities(
    Map<UUID, DimensionUsage> totalByCustomerId,
    Map<UUID, List<DimensionUsage>> dimensionUsagesByCustomerId) {}
