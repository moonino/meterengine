package com.meterengine.metric.repository;

import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

// 일꾼의 수와 대기 줄의 길이를 정해 둔다. 견주는 저장소가 느려져도 밀린 견주기가 메모리와 그 저장소의 연결을 끝없이 잡지 않는다.
public class BoundedShadowReadWorkers implements ShadowReadWorkers, AutoCloseable {

  static final String THREAD_NAME_PREFIX = "shadow-read-";

  private final ScheduledThreadPoolExecutor executor;
  // 실행기의 줄에는 끝이 없어 자리를 따로 센다. 일하는 것과 기다리는 것이 한 자리씩 차지한다.
  private final Semaphore room;
  private final Duration recheckDelay;

  public BoundedShadowReadWorkers(int workerCount, int waitingCapacity, Duration recheckDelay) {
    this.executor = new ScheduledThreadPoolExecutor(workerCount, namedDaemonThreads());
    this.room = new Semaphore(workerCount + waitingCapacity);
    this.recheckDelay = recheckDelay;
  }

  @Override
  public void submit(Runnable comparison) {
    handOver(comparison, executor::execute);
  }

  @Override
  public void submitDelayed(Runnable recheck) {
    handOver(
        recheck, work -> executor.schedule(work, recheckDelay.toMillis(), TimeUnit.MILLISECONDS));
  }

  // 견주기는 응답의 근거가 아니다. 서버가 내려갈 때 기다리던 것까지 마치느라 종료를 늦추지 않는다.
  @Override
  public void close() {
    executor.shutdownNow();
  }

  private void handOver(Runnable work, Consumer<Runnable> toExecutor) {
    takeRoom();
    toExecutor.accept(leavingRoomAfter(work));
  }

  private void takeRoom() {
    if (!room.tryAcquire()) {
      throw new RejectedExecutionException("그림자 조회의 일꾼과 대기 줄이 찼다");
    }
  }

  private Runnable leavingRoomAfter(Runnable comparison) {
    return () -> {
      try {
        comparison.run();
      } finally {
        room.release();
      }
    };
  }

  private static ThreadFactory namedDaemonThreads() {
    AtomicInteger sequence = new AtomicInteger();
    return comparison -> {
      Thread worker = new Thread(comparison, THREAD_NAME_PREFIX + sequence.incrementAndGet());
      worker.setDaemon(true);
      return worker;
    };
  }
}
