package com.meterengine.metric.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.event.api.EventStoreTransition;
import com.meterengine.global.clickhouse.ClickHouseGateway;
import com.meterengine.metric.entity.BillableMetric;
import com.meterengine.metric.repository.BillableMetricRepository;
import com.meterengine.metric.repository.BillableMetricUsageRepository;
import com.meterengine.metric.repository.BoundedShadowReadWorkers;
import com.meterengine.metric.repository.ClickHouseMetricUsageStore;
import com.meterengine.metric.repository.MetricUsageStore;
import com.meterengine.metric.repository.ReadCutoverMetricUsageStore;
import com.meterengine.metric.service.BillableMetricUsageService;
import com.meterengine.metric.service.UsageByStore;
import com.meterengine.metric.service.UsageReconciliation;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class MetricUsageStoreConfigTest {

  private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-01T00:00Z");
  private static final OffsetDateTime END = OffsetDateTime.parse("2027-01-01T00:00Z");
  private static final OffsetDateTime RECEIVED_BEFORE = OffsetDateTime.parse("2026-12-24T03:00Z");
  private static final List<UUID> EVERY_CUSTOMER = null;
  private static final EventStoreTransition SHADOWING_READS =
      new FixedTransition(true, true, false);
  private static final EventStoreTransition NOT_SHADOWING_READS =
      new FixedTransition(true, false, false);
  private static final EventStoreTransition READING_FROM_CLICKHOUSE =
      new FixedTransition(true, true, true);
  private static final EventStoreTransition CLICKHOUSE_ONLY =
      new FixedTransition(false, false, true);

  private static final YearMonth MONTH = YearMonth.of(2026, 12);
  private static final long COMPARED_WITHIN_MILLISECONDS = 2_000;
  private static final int NOT_COMPARED_FOR_MILLISECONDS = 500;
  private static final int TWO_WORKERS = 2;
  private static final int ONE_WAITING = 1;
  private static final Duration RECHECK_DELAY = Duration.ofMillis(300);

  private final ClickHouseGateway clickHouseGateway = mock(ClickHouseGateway.class);
  private final BillableMetricUsageRepository billableMetricUsageRepository =
      mock(BillableMetricUsageRepository.class);
  private final BillableMetricRepository billableMetricRepository =
      mock(BillableMetricRepository.class);
  private final BillableMetricUsageService billableMetricUsageService =
      mock(BillableMetricUsageService.class);

  @Test
  void 주입되는_사용량_저장소는_전환_단계에_따라_읽는_곳을_고르는_저장소다() {
    contextWith(NOT_SHADOWING_READS)
        .run(
            context ->
                assertThat(context.getBean(MetricUsageStore.class))
                    .isInstanceOf(ReadCutoverMetricUsageStore.class));
  }

  @Test
  void 읽기_전환_단계면_요청을_받은_스레드가_ClickHouse에_묻는다() {
    AtomicReference<Thread> askingClickHouse = new AtomicReference<>();
    when(clickHouseGateway.query(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              askingClickHouse.set(Thread.currentThread());
              return List.of();
            });

    contextWith(READING_FROM_CLICKHOUSE)
        .run(
            context -> {
              aggregateWith(context.getBean(MetricUsageStore.class));

              assertThat(askingClickHouse.get()).isSameAs(Thread.currentThread());
            });
  }

  @Test
  void 읽기_전환_단계면_PostgreSQL에는_일꾼이_뒤에서_묻는다() {
    AtomicReference<Thread> askingPostgres = new AtomicReference<>();
    when(billableMetricUsageRepository.aggregate(any(), any(), any(), any(), any()))
        .thenAnswer(
            invocation -> {
              askingPostgres.set(Thread.currentThread());
              throw new IllegalStateException("누가 묻는지만 본다");
            });

    contextWith(READING_FROM_CLICKHOUSE)
        .run(
            context -> {
              aggregateWith(context.getBean(MetricUsageStore.class));

              verify(billableMetricUsageRepository, timeout(COMPARED_WITHIN_MILLISECONDS))
                  .aggregate(any(), any(), any(), any(), any());
              assertThat(askingPostgres.get()).isNotSameAs(Thread.currentThread());
            });
  }

  @Test
  void 쓰기를_멈춘_단계면_ClickHouse에만_묻는다() {
    when(clickHouseGateway.query(any(), any(), any())).thenReturn(List.of());

    contextWith(CLICKHOUSE_ONLY)
        .run(
            context -> {
              aggregateWith(context.getBean(MetricUsageStore.class));

              verify(clickHouseGateway).query(any(), any(), any());
              verify(billableMetricUsageRepository, after(NOT_COMPARED_FOR_MILLISECONDS).never())
                  .aggregate(any(), any(), any(), any(), any());
            });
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

              verify(clickHouseGateway, timeout(COMPARED_WITHIN_MILLISECONDS))
                  .query(any(), any(), any());
            });
  }

  @Test
  void 그림자_조회는_요청을_받은_스레드가_아닌_일꾼이_ClickHouse에_묻는다() {
    AtomicReference<Thread> askingClickHouse = new AtomicReference<>();
    when(clickHouseGateway.query(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              askingClickHouse.set(Thread.currentThread());
              throw new IllegalStateException("누가 묻는지만 본다");
            });

    contextWith(SHADOWING_READS)
        .run(
            context -> {
              aggregateWith(context.getBean(MetricUsageStore.class));

              verify(clickHouseGateway, timeout(COMPARED_WITHIN_MILLISECONDS))
                  .query(any(), any(), any());
              assertThat(askingClickHouse.get()).isNotSameAs(Thread.currentThread());
            });
  }

  @Test
  void 그림자_조회의_일꾼은_설정한_수만큼_함께_일한다() {
    CountDownLatch bothWorking = new CountDownLatch(TWO_WORKERS);
    CountDownLatch mayFinish = new CountDownLatch(1);
    Runnable holdingWorker =
        () -> {
          bothWorking.countDown();
          awaitQuietly(mayFinish);
        };

    contextWith(NOT_SHADOWING_READS)
        .run(
            context -> {
              BoundedShadowReadWorkers workers = context.getBean(BoundedShadowReadWorkers.class);
              workers.submit(holdingWorker);
              workers.submit(holdingWorker);

              assertThat(bothWorking.await(COMPARED_WITHIN_MILLISECONDS, TimeUnit.MILLISECONDS))
                  .isTrue();
              mayFinish.countDown();
            });
  }

  @Test
  void 그림자_조회의_다시_견주기는_설정한_시간_뒤에_한다() {
    CountDownLatch rechecked = new CountDownLatch(1);

    contextWith(NOT_SHADOWING_READS)
        .run(
            context -> {
              long submittedAtNanos = System.nanoTime();
              context.getBean(BoundedShadowReadWorkers.class).submitDelayed(rechecked::countDown);

              assertThat(rechecked.await(COMPARED_WITHIN_MILLISECONDS, TimeUnit.MILLISECONDS))
                  .isTrue();
              assertThat(Duration.ofNanos(System.nanoTime() - submittedAtNanos))
                  .isGreaterThanOrEqualTo(RECHECK_DELAY);
            });
  }

  @Test
  void 컨텍스트를_닫으면_그림자_조회의_일꾼도_닫힌다() {
    AtomicReference<BoundedShadowReadWorkers> workers = new AtomicReference<>();

    contextWith(NOT_SHADOWING_READS)
        .run(context -> workers.set(context.getBean(BoundedShadowReadWorkers.class)));

    assertThatThrownBy(() -> workers.get().submit(() -> {}))
        .isInstanceOf(RejectedExecutionException.class);
  }

  @Test
  void 사용량_대조는_그림자_조회_단계가_아니어도_두_저장소에_묻는다() {
    BillableMetric metric = countMetric();
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));

    contextWith(NOT_SHADOWING_READS)
        .run(
            context -> {
              context.getBean(UsageReconciliation.class).reconcile(MONTH, RECEIVED_BEFORE);

              verify(billableMetricUsageRepository)
                  .aggregate(eq(metric), any(), any(), any(), any());
              verify(clickHouseGateway).query(any(), any(), any());
            });
  }

  // 견줄 때는 그림자 조회를 거치지 않고 저장소 하나씩에서 낸 사용량이 필요하다.
  @Test
  void 저장소마다의_사용량_서비스는_PostgreSQL과_ClickHouse를_하나씩_읽는다() {
    BillableMetricUsageService readingPostgres = mock(BillableMetricUsageService.class);
    BillableMetricUsageService readingClickHouse = mock(BillableMetricUsageService.class);
    when(billableMetricUsageService.reading(billableMetricUsageRepository))
        .thenReturn(readingPostgres);
    when(billableMetricUsageService.reading(any(ClickHouseMetricUsageStore.class)))
        .thenReturn(readingClickHouse);

    contextWith(NOT_SHADOWING_READS)
        .run(
            context ->
                assertThat(context.getBean(UsageByStore.class))
                    .isEqualTo(new UsageByStore(readingPostgres, readingClickHouse)));
  }

  @Test
  void 읽는_곳을_되돌리면_밀려_있던_견주기는_PostgreSQL에_묻지_않는다() {
    AtomicReference<EventStoreTransition> transition =
        new AtomicReference<>(READING_FROM_CLICKHOUSE);
    CountDownLatch rolledBack = new CountDownLatch(1);

    contextWith(transitionReadFrom(transition))
        .run(
            context -> {
              BoundedShadowReadWorkers workers = context.getBean(BoundedShadowReadWorkers.class);
              workers.submit(() -> awaitQuietly(rolledBack));
              workers.submit(() -> awaitQuietly(rolledBack));
              aggregateWith(context.getBean(MetricUsageStore.class));

              transition.set(SHADOWING_READS);
              rolledBack.countDown();

              await()
                  .untilAsserted(
                      () ->
                          assertThat(
                                  context
                                      .getBean(MeterRegistry.class)
                                      .get("meterengine.metric.usage.shadow.read")
                                      .tag("result", "abandoned")
                                      .counter()
                                      .count())
                              .isEqualTo(1));
              verifyNoInteractions(billableMetricUsageRepository);
            });
  }

  private static EventStoreTransition transitionReadFrom(
      AtomicReference<EventStoreTransition> transition) {
    return new EventStoreTransition() {
      @Override
      public boolean writesToBothStores() {
        return transition.get().writesToBothStores();
      }

      @Override
      public boolean shadowsReads() {
        return transition.get().shadowsReads();
      }

      @Override
      public boolean readsFromClickHouse() {
        return transition.get().readsFromClickHouse();
      }
    };
  }

  private ApplicationContextRunner contextWith(EventStoreTransition eventStoreTransition) {
    return new ApplicationContextRunner()
        .withUserConfiguration(MetricUsageStoreConfig.class)
        .withBean(BillableMetricUsageRepository.class, () -> billableMetricUsageRepository)
        .withBean(BillableMetricRepository.class, () -> billableMetricRepository)
        .withBean(BillableMetricUsageService.class, () -> billableMetricUsageService)
        .withBean(ClickHouseGateway.class, () -> clickHouseGateway)
        .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
        .withBean(EventStoreTransition.class, () -> eventStoreTransition)
        .withBean(
            ShadowReadProperties.class,
            () -> new ShadowReadProperties(TWO_WORKERS, ONE_WAITING, RECHECK_DELAY))
        .withBean(Clock.class, Clock::systemUTC)
        .withBean(MeterRegistry.class, SimpleMeterRegistry::new);
  }

  private record FixedTransition(
      boolean writesToBothStores, boolean shadowsReads, boolean readsFromClickHouse)
      implements EventStoreTransition {}

  // 컨텍스트가 닫히며 일꾼을 깨우는 인터럽트는 시험이 보는 것이 아니다.
  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(COMPARED_WITHIN_MILLISECONDS, TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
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
