package com.meterengine.event.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

// 서버가 다 뜬 뒤 옮기는 작업을 한 번 돌리고 서버를 내린다.
// 옮기다 던지면 잡지 않는다. 서버가 실패로 끝나야 Job이 실패를 알고 다시 돌린다.
public class EventBackfillRunner implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(EventBackfillRunner.class);

  private final EventBackfill eventBackfill;
  private final Runnable applicationExit;

  public EventBackfillRunner(EventBackfill eventBackfill, Runnable applicationExit) {
    this.eventBackfill = eventBackfill;
    this.applicationExit = applicationExit;
  }

  @Override
  public void run(ApplicationArguments arguments) {
    LOG.info("이미 쌓인 이벤트를 ClickHouse로 옮기기 시작한다");
    eventBackfill.run();
    LOG.info("옮기기를 마쳤다. 건수는 event_backfill 표에 있다");
    applicationExit.run();
  }
}
