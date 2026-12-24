package com.meterengine.metric.config;

import com.meterengine.event.api.EventStoreTransition;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.metric.repository.BillableMetricRepository;
import com.meterengine.metric.repository.BillableMetricUsageRepository;
import com.meterengine.metric.repository.ClickHouseMetricUsageStore;
import com.meterengine.metric.repository.MetricUsageStore;
import com.meterengine.metric.repository.ShadowReadRecorder;
import com.meterengine.metric.repository.ShadowedMetricUsageStore;
import com.meterengine.metric.service.UsageReconciliation;
import io.micrometer.core.instrument.MeterRegistry;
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
      MeterRegistry meterRegistry) {
    return new ShadowedMetricUsageStore(
        billableMetricUsageRepository,
        new ClickHouseMetricUsageStore(clickHouseGateway, jsonMapper),
        eventStoreTransition::shadowsReads,
        new ShadowReadRecorder(meterRegistry));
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
}
