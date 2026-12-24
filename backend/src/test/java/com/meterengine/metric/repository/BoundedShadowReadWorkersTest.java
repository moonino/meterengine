package com.meterengine.metric.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class BoundedShadowReadWorkersTest {

  private static final int ONE_WORKER = 1;
  private static final int ONE_WAITING = 1;
  private static final long WAIT_SECONDS = 5;
  private static final Duration RECHECK_DELAY = Duration.ofMillis(300);
  private static final Runnable NOTHING = () -> {};

  private final BoundedShadowReadWorkers workers =
      new BoundedShadowReadWorkers(ONE_WORKER, ONE_WAITING, RECHECK_DELAY);
  private final CountDownLatch workerStarted = new CountDownLatch(1);
  private final CountDownLatch workerMayFinish = new CountDownLatch(1);

  @AfterEach
  void closeWorkers() {
    workerMayFinish.countDown();
    workers.close();
  }

  @Test
  void 맡긴_일은_맡긴_스레드가_아닌_일꾼이_한다() throws InterruptedException {
    AtomicReference<Thread> working = new AtomicReference<>();
    CountDownLatch done = new CountDownLatch(1);

    workers.submit(
        () -> {
          working.set(Thread.currentThread());
          done.countDown();
        });

    assertThat(done.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
    assertThat(working.get()).isNotSameAs(Thread.currentThread());
  }

  @Test
  void 일꾼의_스레드는_이름으로_알아볼_수_있다() throws InterruptedException {
    AtomicReference<String> workerName = new AtomicReference<>();
    CountDownLatch done = new CountDownLatch(1);

    workers.submit(
        () -> {
          workerName.set(Thread.currentThread().getName());
          done.countDown();
        });

    assertThat(done.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
    assertThat(workerName.get()).startsWith(BoundedShadowReadWorkers.THREAD_NAME_PREFIX);
  }

  @Test
  void 일꾼이_바쁘면_대기_줄만큼은_받아_둔다() throws InterruptedException {
    CountDownLatch waitingDone = new CountDownLatch(1);
    keepWorkerBusy();

    workers.submit(waitingDone::countDown);

    assertThat(waitingDone.getCount()).isEqualTo(1);
    workerMayFinish.countDown();
    assertThat(waitingDone.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void 일꾼도_대기_줄도_차면_거절한다() throws InterruptedException {
    keepWorkerBusy();
    workers.submit(NOTHING);

    assertThatThrownBy(() -> workers.submit(NOTHING))
        .isInstanceOf(RejectedExecutionException.class);
  }

  @Test
  void 미룬_일은_정해_둔_시간이_지난_뒤에_한다() throws InterruptedException {
    AtomicLong finishedAtNanos = new AtomicLong();
    CountDownLatch done = new CountDownLatch(1);
    long submittedAtNanos = System.nanoTime();

    workers.submitDelayed(
        () -> {
          finishedAtNanos.set(System.nanoTime());
          done.countDown();
        });

    assertThat(done.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
    assertThat(Duration.ofNanos(finishedAtNanos.get() - submittedAtNanos))
        .isGreaterThanOrEqualTo(RECHECK_DELAY);
  }

  @Test
  void 미룬_일도_기다리는_동안_자리를_차지한다() {
    workers.submitDelayed(NOTHING);
    workers.submitDelayed(NOTHING);

    assertThatThrownBy(() -> workers.submit(NOTHING))
        .isInstanceOf(RejectedExecutionException.class);
  }

  @Test
  void 자리가_없으면_미룬_일도_거절한다() throws InterruptedException {
    keepWorkerBusy();
    workers.submit(NOTHING);

    assertThatThrownBy(() -> workers.submitDelayed(NOTHING))
        .isInstanceOf(RejectedExecutionException.class);
  }

  @Test
  void 미룬_일을_마치면_자리가_난다() throws InterruptedException {
    CountDownLatch bothDone = new CountDownLatch(2);
    workers.submitDelayed(bothDone::countDown);
    workers.submitDelayed(bothDone::countDown);
    assertThat(bothDone.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
    CountDownLatch nextDone = new CountDownLatch(1);

    submitWhenRoomIsLeft(nextDone::countDown);

    assertThat(nextDone.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void 닫으면_기다리던_일은_하지_않는다() throws InterruptedException {
    CountDownLatch waitingDone = new CountDownLatch(1);
    keepWorkerBusy();
    workers.submit(waitingDone::countDown);

    workers.close();
    workerMayFinish.countDown();

    assertThat(waitingDone.await(1, TimeUnit.SECONDS)).isFalse();
  }

  @Test
  void 닫은_뒤에는_받지_않는다() {
    workers.close();

    assertThatThrownBy(() -> workers.submit(NOTHING))
        .isInstanceOf(RejectedExecutionException.class);
  }

  // 일꾼은 일을 마친 바로 뒤에 자리를 내놓는다. 일이 끝났다는 신호와 자리가 나는 때 사이의 틈을 기다린다.
  private void submitWhenRoomIsLeft(Runnable comparison) throws InterruptedException {
    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
    while (true) {
      try {
        workers.submit(comparison);
        return;
      } catch (RejectedExecutionException withoutRoom) {
        if (System.nanoTime() > deadlineNanos) {
          throw withoutRoom;
        }
        Thread.onSpinWait();
      }
    }
  }

  private void keepWorkerBusy() throws InterruptedException {
    workers.submit(
        () -> {
          workerStarted.countDown();
          awaitQuietly(workerMayFinish);
        });
    assertThat(workerStarted.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
  }

  // 닫을 때 일꾼을 깨우는 인터럽트는 시험이 보는 것이 아니다.
  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
