package com.meterengine.metric.repository;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

// 일꾼의 수와 대기 줄의 길이를 정해 둔다. 견주는 저장소가 느려져도 밀린 견주기가 메모리와 그 저장소의 연결을 끝없이 잡지 않는다.
public class BoundedShadowReadWorkers implements ShadowReadWorkers, AutoCloseable {

  static final String THREAD_NAME_PREFIX = "shadow-read-";
  private static final long IDLE_WORKERS_STAY = 0L;

  private final ThreadPoolExecutor executor;

  public BoundedShadowReadWorkers(int workerCount, int waitingCapacity) {
    this.executor =
        new ThreadPoolExecutor(
            workerCount,
            workerCount,
            IDLE_WORKERS_STAY,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(waitingCapacity),
            namedDaemonThreads());
  }

  @Override
  public void submit(Runnable comparison) {
    executor.execute(comparison);
  }

  // 견주기는 응답의 근거가 아니다. 서버가 내려갈 때 기다리던 것까지 마치느라 종료를 늦추지 않는다.
  @Override
  public void close() {
    executor.shutdownNow();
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
