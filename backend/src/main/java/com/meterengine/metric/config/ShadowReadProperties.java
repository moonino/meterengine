package com.meterengine.metric.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

// 그림자 조회를 응답 뒤에서 견주는 일꾼의 수와, 일꾼이 다 바쁠 때 기다리게 둘 견주기의 수다.
// recheckDelay는 처음 견줘 달랐을 때 다시 견주기까지 두는 시간이다.
@ConfigurationProperties("meterengine.metric.shadow-read")
public record ShadowReadProperties(int workers, int waitingCapacity, Duration recheckDelay) {}
