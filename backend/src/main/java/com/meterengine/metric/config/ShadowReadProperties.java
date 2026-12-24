package com.meterengine.metric.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

// 그림자 조회를 응답 뒤에서 견주는 일꾼의 수와, 일꾼이 다 바쁠 때 기다리게 둘 견주기의 수다.
@ConfigurationProperties("meterengine.metric.shadow-read")
public record ShadowReadProperties(int workers, int waitingCapacity) {}
