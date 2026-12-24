package com.meterengine.metric.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.event.api.EventStoreTransition;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.metric.entity.BillableMetric;
import com.meterengine.metric.repository.BillableMetricUsageRepository;
import com.meterengine.metric.repository.MetricUsageStore;
import com.meterengine.metric.repository.ShadowedMetricUsageStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class MetricUsageStoreConfigTest {

  private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-01T00:00Z");
  private static final OffsetDateTime END = OffsetDateTime.parse("2027-01-01T00:00Z");
  private static final OffsetDateTime RECEIVED_BEFORE = OffsetDateTime.parse("2026-12-24T03:00Z");
  private static final List<UUID> EVERY_CUSTOMER = null;
  private static final EventStoreTransition SHADOWING_READS = () -> true;
  private static final EventStoreTransition NOT_SHADOWING_READS = () -> false;

  private final ClickHouseGateway clickHouseGateway = mock(ClickHouseGateway.class);

  @Test
  void 주입되는_사용량_저장소는_그림자_조회를_하는_저장소다() {
    contextWith(NOT_SHADOWING_READS)
        .run(
            context ->
                assertThat(context.getBean(MetricUsageStore.class))
                    .isInstanceOf(ShadowedMetricUsageStore.class));
  }

  @Test
  void 그림자_조회_단계가_아니면_ClickHouse에_묻지_않는다() {
    contextWith(NOT_SHADOWING_READS)
        .run(
            context -> {
              aggregateWith(context.getBean(MetricUsageStore.class));

              verifyNoInteractions(clickHouseGateway);
            });
  }

  @Test
  void 그림자_조회_단계면_ClickHouse에도_묻는다() {
    contextWith(SHADOWING_READS)
        .run(
            context -> {
              aggregateWith(context.getBean(MetricUsageStore.class));

              verify(clickHouseGateway).query(any(), any(), any());
            });
  }

  private ApplicationContextRunner contextWith(EventStoreTransition eventStoreTransition) {
    return new ApplicationContextRunner()
        .withUserConfiguration(MetricUsageStoreConfig.class)
        .withBean(
            BillableMetricUsageRepository.class, () -> mock(BillableMetricUsageRepository.class))
        .withBean(ClickHouseGateway.class, () -> clickHouseGateway)
        .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
        .withBean(EventStoreTransition.class, () -> eventStoreTransition)
        .withBean(MeterRegistry.class, SimpleMeterRegistry::new);
  }

  private static void aggregateWith(MetricUsageStore metricUsageStore) {
    metricUsageStore.aggregate(countMetric(), START, END, RECEIVED_BEFORE, EVERY_CUSTOMER);
  }

  private static BillableMetric countMetric() {
    BillableMetric metric = mock(BillableMetric.class);
    when(metric.getAggregation()).thenReturn("count");
    when(metric.getDimensionProperties()).thenReturn(List.of());
    return metric;
  }
}
