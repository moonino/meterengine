package com.meterengine.event.repository;

import com.meterengine.event.api.EventStoreTransition;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

// 묶음마다 표를 읽지 않도록 단계를 잠깐 기억한다. 표의 값을 바꾸면 이 간격 안에 모든 서버가 따라온다.
@Component
public class EventStoreStageCache implements EventStoreTransition {

  static final Duration REFRESH_INTERVAL = Duration.ofSeconds(5);

  private final EventStoreStageRepository eventStoreStageRepository;
  private final Clock clock;
  // 여러 스레드가 함께 읽는다. 동시에 다시 읽어도 같은 값을 덮어쓸 뿐이라 잠그지 않는다.
  private volatile Reading lastReading;

  public EventStoreStageCache(EventStoreStageRepository eventStoreStageRepository, Clock clock) {
    this.eventStoreStageRepository = eventStoreStageRepository;
    this.clock = clock;
  }

  public EventStoreStage current() {
    Instant now = clock.instant();
    Reading reading = lastReading;
    if (reading == null || !now.isBefore(reading.readAt().plus(REFRESH_INTERVAL))) {
      reading = new Reading(eventStoreStageRepository.find(), now);
      lastReading = reading;
    }
    return reading.stage();
  }

  @Override
  public boolean writesToClickHouse() {
    return current().writesToClickHouse();
  }

  @Override
  public boolean shadowsReads() {
    return current().shadowsReads();
  }

  @Override
  public boolean readsFromClickHouse() {
    return current().readsFromClickHouse();
  }

  private record Reading(EventStoreStage stage, Instant readAt) {}
}
