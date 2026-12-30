package com.meterengine.metric.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.DimensionUsage;
import com.meterengine.metric.entity.BillableMetric;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class ShadowedMetricUsageStoreTest {

  private static final UUID CUSTOMER = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-01T00:00Z");
  private static final OffsetDateTime END = OffsetDateTime.parse("2027-01-01T00:00Z");
  private static final OffsetDateTime RECEIVED_BEFORE = OffsetDateTime.parse("2026-12-24T03:00Z");
  private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-24T10:00Z");
  private static final OffsetDateTime WITHOUT_RECEIVED_END = null;
  private static final Clock CLOCK = Clock.fixed(NOW.toInstant(), ZoneOffset.UTC);
  private static final List<UUID> CUSTOMERS = List.of(CUSTOMER);
  private static final AggregatedQuantities THIRTY = totalOf("30");
  private static final AggregatedQuantities THIRTY_ONE = totalOf("31");
  // 고객 전체의 표가 없어 견주는 코드가 던진다.
  private static final AggregatedQuantities INCOMPARABLE = new AggregatedQuantities(null, Map.of());
  private static final ShadowReadSwitch ON = () -> true;
  private static final ShadowReadSwitch OFF = () -> false;

  private final BillableMetric metric = mock(BillableMetric.class);
  private final MetricUsageStore primary = mock(MetricUsageStore.class);
  private final MetricUsageStore shadow = mock(MetricUsageStore.class);
  private final ShadowReadRecorder recorder = mock(ShadowReadRecorder.class);
  private final HeldWorkers workers = new HeldWorkers();

  @Test
  void 그림자_조회가_꺼져_있으면_견주는_저장소에_묻지_않는다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);

    AggregatedQuantities answer = aggregateWith(OFF);

    assertThat(answer).isSameAs(THIRTY);
    verifyNoInteractions(shadow, recorder);
  }

  @Test
  void 그림자_조회가_켜져_있어도_응답은_기준_저장소의_값이다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);

    assertThat(aggregateWith(ON)).isSameAs(THIRTY);
  }

  @Test
  void 두_집계가_같으면_다른_줄_없이_기록한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);

    aggregateWith(ON);

    verify(recorder).recordComparison(metric, List.of());
  }

  @Test
  void 처음_견줘_다르면_기록하지_않고_다시_견주기를_미뤄_둔다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);

    aggregateWith(ON);

    assertThat(workers.heldRechecks()).isEqualTo(1);
    verifyNoInteractions(recorder);
  }

  @Test
  void 다시_견줘도_다르면_다른_줄을_기록한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);
    aggregateWith(ON);

    workers.passRecheckDelay();

    verify(recorder).recordComparison(metric, UsageComparison.differences(THIRTY, THIRTY_ONE));
  }

  @Test
  void 다시_견줘_같으면_다름이_아니라_가라앉음으로_기록한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS))
        .thenReturn(THIRTY, THIRTY_ONE);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);
    aggregateWith(ON);

    workers.passRecheckDelay();

    verify(recorder).recordSettled();
    verify(recorder, never()).recordComparison(any(), any());
  }

  @Test
  void 다시_견줄_때는_두_저장소에_모두_다시_묻는다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);
    aggregateWith(ON);

    workers.passRecheckDelay();

    verify(primary, times(2)).aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);
    verify(shadow, times(2)).aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);
  }

  @Test
  void 받은_시각의_끝이_없는_조회는_다름을_본_시각_전에_받은_이벤트로_다시_견준다() {
    when(primary.aggregate(metric, START, END, WITHOUT_RECEIVED_END, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, WITHOUT_RECEIVED_END, CUSTOMERS))
        .thenReturn(THIRTY_ONE);
    when(primary.aggregate(metric, START, END, NOW, CUSTOMERS)).thenReturn(THIRTY_ONE);
    when(shadow.aggregate(metric, START, END, NOW, CUSTOMERS)).thenReturn(THIRTY_ONE);
    storeWith(ON, workers).aggregate(metric, START, END, WITHOUT_RECEIVED_END, CUSTOMERS);
    workers.work();

    workers.passRecheckDelay();

    verify(primary).aggregate(metric, START, END, NOW, CUSTOMERS);
    verify(shadow).aggregate(metric, START, END, NOW, CUSTOMERS);
  }

  @Test
  void 다시_견주기를_맡기지_못하면_건너뜀으로_기록한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);

    storeWith(ON, new WorkersWithoutRoomForRecheck())
        .aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);

    verify(recorder).recordSkipped();
    verify(recorder, never()).recordComparison(any(), any());
  }

  @Test
  void 다시_견줄_때_기준_저장소가_실패하면_실패로_기록한다() {
    RuntimeException primaryFailure = new IllegalStateException("PostgreSQL이 답하지 않는다");
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS))
        .thenReturn(THIRTY)
        .thenThrow(primaryFailure);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);
    aggregateWith(ON);

    workers.passRecheckDelay();

    verify(recorder).recordFailure(metric, primaryFailure);
  }

  @Test
  void 견주는_저장소가_실패해도_응답은_기준_저장소의_값이고_실패를_기록한다() {
    RuntimeException shadowFailure = new IllegalStateException("ClickHouse가 답하지 않는다");
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(any(), any(), any(), any(), any())).thenThrow(shadowFailure);

    AggregatedQuantities answer = aggregateWith(ON);

    assertThat(answer).isSameAs(THIRTY);
    verify(recorder).recordFailure(metric, shadowFailure);
  }

  @Test
  void 견주다가_실패해도_응답은_기준_저장소의_값이고_실패를_기록한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(INCOMPARABLE);

    AggregatedQuantities answer = aggregateWith(ON);

    assertThat(answer).isSameAs(THIRTY);
    verify(recorder).recordFailure(eq(metric), any(NullPointerException.class));
  }

  @Test
  void 기준_저장소가_실패하면_견주지_않고_그대로_던진다() {
    RuntimeException primaryFailure = new IllegalStateException("PostgreSQL이 답하지 않는다");
    when(primary.aggregate(any(), any(), any(), any(), any())).thenThrow(primaryFailure);

    assertThatThrownBy(() -> aggregateWith(ON)).isSameAs(primaryFailure);
    verifyNoInteractions(shadow, recorder);
  }

  @Test
  void 견주는_저장소가_계산하지_못하는_집계는_실패와_따로_기록한다() {
    UncomputableUsageException uncomputable = new UncomputableUsageException("아직 계산하지 않는 집계다");
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(any(), any(), any(), any(), any())).thenThrow(uncomputable);

    AggregatedQuantities answer = aggregateWith(ON);

    assertThat(answer).isSameAs(THIRTY);
    verify(recorder).recordUncomputable(metric, uncomputable);
    verify(recorder, never()).recordFailure(any(), any());
  }

  @Test
  void 견주기는_응답한_뒤에_일꾼이_한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);

    AggregatedQuantities answer =
        storeWith(ON, workers).aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);

    assertThat(answer).isSameAs(THIRTY);
    verifyNoInteractions(shadow, recorder);
    workers.work();
    verify(recorder).recordComparison(metric, List.of());
  }

  @Test
  void 일꾼이_받지_못하면_견주지_않고_건너뜀으로_기록한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);

    AggregatedQuantities answer =
        storeWith(ON, new WorkersWithoutRoom())
            .aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);

    assertThat(answer).isSameAs(THIRTY);
    verify(recorder).recordSkipped();
    verifyNoInteractions(shadow);
  }

  @Test
  void 일꾼이_시작하기_전에_그림자_조회가_꺼지면_묻지_않고_버림으로_기록한다() {
    AtomicBoolean shadowing = new AtomicBoolean(true);
    storeWith(shadowing::get, workers).aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);

    shadowing.set(false);
    workers.work();

    verify(recorder).recordAbandoned();
    verifyNoInteractions(shadow);
  }

  @Test
  void 다시_견주기_전에_그림자_조회가_꺼지면_두_저장소에_다시_묻지_않는다() {
    AtomicBoolean shadowing = new AtomicBoolean(true);
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);
    aggregateWith(shadowing::get);

    shadowing.set(false);
    workers.passRecheckDelay();

    verify(recorder).recordAbandoned();
    verify(primary, times(1)).aggregate(any(), any(), any(), any(), any());
    verify(shadow, times(1)).aggregate(any(), any(), any(), any(), any());
  }

  // 응답을 받은 뒤 일꾼이 처음 견주기까지 마친 때를 만든다.
  private AggregatedQuantities aggregateWith(ShadowReadSwitch shadowReadSwitch) {
    AggregatedQuantities answer =
        storeWith(shadowReadSwitch, workers)
            .aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);
    workers.work();
    return answer;
  }

  private ShadowedMetricUsageStore storeWith(
      ShadowReadSwitch shadowReadSwitch, ShadowReadWorkers shadowReadWorkers) {
    return new ShadowedMetricUsageStore(
        primary, shadow, shadowReadSwitch, recorder, shadowReadWorkers, CLOCK);
  }

  // 맡은 일을 들고 있다가 시험이 시킬 때 한다. 일꾼이 일하는 때와 미룬 시간이 지나는 때를 시험이 정한다.
  private static final class HeldWorkers implements ShadowReadWorkers {
    private final List<Runnable> comparisons = new ArrayList<>();
    private final List<Runnable> rechecks = new ArrayList<>();

    @Override
    public void submit(Runnable comparison) {
      comparisons.add(comparison);
    }

    @Override
    public void submitDelayed(Runnable recheck) {
      rechecks.add(recheck);
    }

    void work() {
      runAndForget(comparisons);
    }

    void passRecheckDelay() {
      runAndForget(rechecks);
    }

    int heldRechecks() {
      return rechecks.size();
    }

    private static void runAndForget(List<Runnable> held) {
      List<Runnable> due = List.copyOf(held);
      held.clear();
      due.forEach(Runnable::run);
    }
  }

  private static final class WorkersWithoutRoom implements ShadowReadWorkers {
    @Override
    public void submit(Runnable comparison) {
      throw new RejectedExecutionException("일꾼도 대기 줄도 찼다");
    }

    @Override
    public void submitDelayed(Runnable recheck) {
      throw new RejectedExecutionException("일꾼도 대기 줄도 찼다");
    }
  }

  // 처음 견주기는 그 자리에서 하고, 그사이 줄이 차서 다시 견주기는 받지 못한다.
  private static final class WorkersWithoutRoomForRecheck implements ShadowReadWorkers {
    @Override
    public void submit(Runnable comparison) {
      comparison.run();
    }

    @Override
    public void submitDelayed(Runnable recheck) {
      throw new RejectedExecutionException("대기 줄이 찼다");
    }
  }

  private static AggregatedQuantities totalOf(String quantity) {
    return new AggregatedQuantities(
        Map.of(CUSTOMER, new DimensionUsage(Map.of(), new BigDecimal(quantity))), Map.of());
  }
}
