package com.meterengine.event.config;

import com.meterengine.event.repository.ClickHouseEventStore;
import com.meterengine.event.repository.EventBackfillProgressRepository;
import com.meterengine.event.repository.EventBackfillSourceRepository;
import com.meterengine.event.repository.EventStoreStageRepository;
import com.meterengine.event.service.EventBackfill;
import com.meterengine.event.service.EventBackfillRunner;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.global.config.ConditionalOnServerRole;
import com.meterengine.global.config.ServerRole;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// 역할이 backfill인 서버만 옮기는 작업을 돌린다. 요청을 받는 서버가 뜰 때 따라 돌지 않게 all에도 넣지 않는다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnServerRole(ServerRole.BACKFILL)
public class EventBackfillConfig {

  // 단계와 상관없이 ClickHouse에만 넣는다. 이중 쓰기와 같은 저장소 코드라 넣는 꼴이 같다.
  @Bean
  EventBackfill eventBackfill(
      EventBackfillSourceRepository eventBackfillSourceRepository,
      ClickHouseGateway clickHouseGateway,
      EventBackfillProgressRepository eventBackfillProgressRepository,
      EventStoreStageRepository eventStoreStageRepository,
      Clock clock,
      EventBackfillProperties eventBackfillProperties) {
    return new EventBackfill(
        eventBackfillSourceRepository,
        new ClickHouseEventStore(clickHouseGateway),
        eventBackfillProgressRepository,
        eventStoreStageRepository,
        () -> sleep(eventBackfillProperties.pause()),
        clock,
        eventBackfillProperties.batchSize());
  }

  // 웹 서버가 떠 있어 일을 마쳐도 프로세스가 남는다. 컨텍스트를 닫고 종료 코드 0으로 끝내야 Job이 끝난 것으로 센다.
  @Bean
  EventBackfillRunner eventBackfillRunner(
      EventBackfill eventBackfill, ApplicationContext applicationContext) {
    return new EventBackfillRunner(
        eventBackfill, () -> System.exit(SpringApplication.exit(applicationContext)));
  }

  private static void sleep(Duration pause) {
    try {
      Thread.sleep(pause);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("옮기는 작업이 묶음 사이에 쉬다가 멈추라는 신호를 받았다", interrupted);
    }
  }
}
