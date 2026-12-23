package com.meterengine.event.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.meterengine.event.repository.EventBackfillProgressRepository;
import com.meterengine.event.repository.EventBackfillSourceRepository;
import com.meterengine.event.repository.EventStoreStageRepository;
import com.meterengine.event.service.EventBackfillRunner;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class EventBackfillConfigTest {

  private final ApplicationContextRunner contextRunner =
      new ApplicationContextRunner()
          .withUserConfiguration(EventBackfillConfig.class)
          .withBean(
              EventBackfillSourceRepository.class, () -> mock(EventBackfillSourceRepository.class))
          .withBean(
              EventBackfillProgressRepository.class,
              () -> mock(EventBackfillProgressRepository.class))
          .withBean(EventStoreStageRepository.class, () -> mock(EventStoreStageRepository.class))
          .withBean(ClickHouseGateway.class, () -> mock(ClickHouseGateway.class))
          .withBean(Clock.class, Clock::systemUTC)
          .withBean(
              EventBackfillProperties.class,
              () -> new EventBackfillProperties(1000, Duration.ofMillis(100)));

  @Test
  void 역할이_backfill이면_옮기는_작업을_돌린다() {
    contextRunner
        .withPropertyValues("meterengine.role=backfill")
        .run(context -> assertThat(context).hasSingleBean(EventBackfillRunner.class));
  }

  // 요청을 받는 서버가 뜰 때마다 옮기기가 따라 돌면 안 된다.
  @Test
  void 역할을_주지_않으면_옮기는_작업을_돌리지_않는다() {
    contextRunner.run(context -> assertThat(context).doesNotHaveBean(EventBackfillRunner.class));
  }
}
