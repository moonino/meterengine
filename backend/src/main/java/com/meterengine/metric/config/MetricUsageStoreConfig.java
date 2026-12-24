package com.meterengine.metric.config;

import com.meterengine.event.api.EventStoreTransition;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.metric.repository.BillableMetricRepository;
import com.meterengine.metric.repository.BillableMetricUsageRepository;
import com.meterengine.metric.repository.BoundedShadowReadWorkers;
import com.meterengine.metric.repository.ClickHouseMetricUsageStore;
import com.meterengine.metric.repository.MetricUsageStore;
import com.meterengine.metric.repository.ShadowReadRecorder;
import com.meterengine.metric.repository.ShadowReadWorkers;
import com.meterengine.metric.repository.ShadowedMetricUsageStore;
import com.meterengine.metric.service.BillableMetricUsageService;
import com.meterengine.metric.service.UsageByStore;
import com.meterengine.metric.service.UsageReconciliation;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class MetricUsageStoreConfig {

  // MetricUsageStore를 받는 곳은 이 저장소를 받는다. PostgreSQL 구현(BillableMetricUsageRepository)도 빈이라 우선순위를 준다.
  @Bean
  @Primary
  MetricUsageStore shadowedMetricUsageStore(
      BillableMetricUsageRepository billableMetricUsageRepository,
      ClickHouseGateway clickHouseGateway,
      JsonMapper jsonMapper,
      EventStoreTransition eventStoreTransition,
      MeterRegistry meterRegistry,
      ShadowReadWorkers shadowReadWorkers,
      Clock clock) {
    return new ShadowedMetricUsageStore(
        billableMetricUsageRepository,
        new ClickHouseMetricUsageStore(clickHouseGateway, jsonMapper),
        eventStoreTransition::shadowsReads,
        new ShadowReadRecorder(meterRegistry),
        shadowReadWorkers,
        clock);
  }

  // 컨텍스트가 닫힐 때 Spring이 close를 불러 일꾼의 스레드를 거둔다.
  @Bean
  BoundedShadowReadWorkers shadowReadWorkers(ShadowReadProperties shadowReadProperties) {
    return new BoundedShadowReadWorkers(
        shadowReadProperties.workers(),
        shadowReadProperties.waitingCapacity(),
        shadowReadProperties.recheckDelay());
  }

  // 견줄 때는 단계와 무관하게 두 저장소에 각각 묻는다.
  @Bean
  UsageReconciliation usageReconciliation(
      BillableMetricUsageRepository billableMetricUsageRepository,
      ClickHouseGateway clickHouseGateway,
      JsonMapper jsonMapper,
      BillableMetricRepository billableMetricRepository) {
    return new UsageReconciliation(
        billableMetricUsageRepository,
        new ClickHouseMetricUsageStore(clickHouseGateway, jsonMapper),
        billableMetricRepository);
  }

  // 견줄 때는 그림자 조회를 거치지 않고 저장소 하나씩에서 낸 사용량이 필요하다.
  @Bean
  UsageByStore usageByStore(
      BillableMetricUsageService billableMetricUsageService,
      BillableMetricUsageRepository billableMetricUsageRepository,
      ClickHouseGateway clickHouseGateway,
      JsonMapper jsonMapper) {
    return new UsageByStore(
        billableMetricUsageService.reading(billableMetricUsageRepository),
        billableMetricUsageService.reading(
            new ClickHouseMetricUsageStore(clickHouseGateway, jsonMapper)));
  }
}
