package com.meterengine.event.config;

import com.meterengine.customer.api.CustomerNames;
import com.meterengine.event.api.EventMeters;
import com.meterengine.event.api.EventStoreTransition;
import com.meterengine.event.api.InvoicedCustomers;
import com.meterengine.event.repository.ClickHouseEventIssueStore;
import com.meterengine.event.repository.ClickHouseEventReadStore;
import com.meterengine.event.repository.ClickHouseEventStore;
import com.meterengine.event.repository.ClickHouseUnbilledEventStore;
import com.meterengine.event.repository.EventIssueRepository;
import com.meterengine.event.repository.EventIssueStore;
import com.meterengine.event.repository.EventReadStore;
import com.meterengine.event.repository.EventRepository;
import com.meterengine.event.repository.EventStore;
import com.meterengine.event.repository.EventStoreStageCache;
import com.meterengine.event.repository.ReadCutoverEventIssueStore;
import com.meterengine.event.repository.ReadCutoverEventReadStore;
import com.meterengine.event.repository.ReadCutoverUnbilledEventStore;
import com.meterengine.event.repository.StagedEventStore;
import com.meterengine.event.repository.UnbilledEventRepository;
import com.meterengine.event.repository.UnbilledEventStore;
import com.meterengine.event.service.EventCountReconciliation;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class EventStoreConfig {

  // EventStore를 받는 곳은 이 저장소를 받는다. PostgreSQL 구현(EventRepository)도 빈이라 우선순위를 준다.
  @Bean
  @Primary
  EventStore stagedEventStore(
      EventRepository eventRepository,
      ClickHouseGateway clickHouseGateway,
      EventStoreStageCache eventStoreStageCache) {
    return new StagedEventStore(
        eventRepository, new ClickHouseEventStore(clickHouseGateway), eventStoreStageCache);
  }

  // EventReadStore를 받는 곳은 이 저장소를 받는다. 읽는 곳은 사용량과 같은 단계 값으로 옮긴다.
  @Bean
  @Primary
  EventReadStore readCutoverEventReadStore(
      EventRepository eventRepository,
      ClickHouseGateway clickHouseGateway,
      CustomerNames customerNames,
      EventStoreTransition eventStoreTransition) {
    return new ReadCutoverEventReadStore(
        eventRepository,
        new ClickHouseEventReadStore(clickHouseGateway, customerNames),
        eventStoreTransition::readsFromClickHouse);
  }

  @Bean
  @Primary
  UnbilledEventStore readCutoverUnbilledEventStore(
      UnbilledEventRepository unbilledEventRepository,
      ClickHouseGateway clickHouseGateway,
      EventMeters eventMeters,
      EventStoreTransition eventStoreTransition) {
    return new ReadCutoverUnbilledEventStore(
        unbilledEventRepository,
        new ClickHouseUnbilledEventStore(clickHouseGateway, eventMeters),
        eventStoreTransition::readsFromClickHouse);
  }

  @Bean
  @Primary
  EventIssueStore readCutoverEventIssueStore(
      EventIssueRepository eventIssueRepository,
      ClickHouseGateway clickHouseGateway,
      EventMeters eventMeters,
      CustomerNames customerNames,
      InvoicedCustomers invoicedCustomers,
      JsonMapper jsonMapper,
      EventStoreTransition eventStoreTransition) {
    return new ReadCutoverEventIssueStore(
        eventIssueRepository,
        new ClickHouseEventIssueStore(
            clickHouseGateway, eventMeters, customerNames, invoicedCustomers, jsonMapper),
        eventStoreTransition::readsFromClickHouse);
  }

  // 견줄 때는 단계와 무관하게 두 저장소에 각각 묻는다.
  @Bean
  EventCountReconciliation eventCountReconciliation(
      EventRepository eventRepository, ClickHouseGateway clickHouseGateway) {
    return new EventCountReconciliation(
        eventRepository, new ClickHouseEventStore(clickHouseGateway));
  }
}
