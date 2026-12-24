package com.meterengine.metric.service;

// 저장소 하나씩만 읽는 사용량 서비스 둘이다. primary는 응답에 쓰는 저장소, shadow는 견주는 저장소를 읽는다.
public record UsageByStore(BillableMetricUsageService primary, BillableMetricUsageService shadow) {}
