package com.meterengine.event.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.TestcontainersConfiguration;
import com.meterengine.event.repository.EventStore;
import com.meterengine.event.repository.StagedEventStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class EventStoreConfigTest {

  @Autowired private EventStore eventStore;

  @Test
  void 주입되는_이벤트_저장소는_전환_단계를_따르는_저장소다() {
    assertThat(eventStore).isInstanceOf(StagedEventStore.class);
  }
}
