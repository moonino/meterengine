package com.meterengine.metric.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.DimensionUsage;
import com.meterengine.metric.entity.BillableMetric;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;

class ShadowedMetricUsageStoreTest {

  private static final UUID CUSTOMER = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-01T00:00Z");
  private static final OffsetDateTime END = OffsetDateTime.parse("2027-01-01T00:00Z");
  private static final OffsetDateTime RECEIVED_BEFORE = OffsetDateTime.parse("2026-12-24T03:00Z");
  private static final List<UUID> CUSTOMERS = List.of(CUSTOMER);
  private static final AggregatedQuantities THIRTY = totalOf("30");
  private static final AggregatedQuantities THIRTY_ONE = totalOf("31");
  // 고객 전체의 표가 없어 견주는 코드가 던진다.
  private static final AggregatedQuantities INCOMPARABLE = new AggregatedQuantities(null, Map.of());
  private static final ShadowReadSwitch ON = () -> true;
  private static final ShadowReadSwitch OFF = () -> false;
  private static final ShadowReadWorkers COMPARING_AT_ONCE = Runnable::run;
  private static final ShadowReadWorkers WITHOUT_ROOM =
      comparison -> {
        throw new RejectedExecutionException("일꾼도 대기 줄도 찼다");
      };

  private final BillableMetric metric = mock(BillableMetric.class);
  private final MetricUsageStore primary = mock(MetricUsageStore.class);
  private final MetricUsageStore shadow = mock(MetricUsageStore.class);
  private final ShadowReadRecorder recorder = mock(ShadowReadRecorder.class);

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
  void 두_집계가_다르면_다른_줄을_기록한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY_ONE);

    aggregateWith(ON);

    verify(recorder).recordComparison(metric, UsageComparison.differences(THIRTY, THIRTY_ONE));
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
    List<Runnable> handedOver = new ArrayList<>();
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);
    when(shadow.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);

    AggregatedQuantities answer = aggregateWith(ON, handedOver::add);

    assertThat(answer).isSameAs(THIRTY);
    verifyNoInteractions(shadow, recorder);
    handedOver.forEach(Runnable::run);
    verify(recorder).recordComparison(metric, List.of());
  }

  @Test
  void 일꾼이_받지_못하면_견주지_않고_건너뜀으로_기록한다() {
    when(primary.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS)).thenReturn(THIRTY);

    AggregatedQuantities answer = aggregateWith(ON, WITHOUT_ROOM);

    assertThat(answer).isSameAs(THIRTY);
    verify(recorder).recordSkipped();
    verifyNoInteractions(shadow);
  }

  private AggregatedQuantities aggregateWith(ShadowReadSwitch shadowReadSwitch) {
    return aggregateWith(shadowReadSwitch, COMPARING_AT_ONCE);
  }

  private AggregatedQuantities aggregateWith(
      ShadowReadSwitch shadowReadSwitch, ShadowReadWorkers shadowReadWorkers) {
    return new ShadowedMetricUsageStore(
            primary, shadow, shadowReadSwitch, recorder, shadowReadWorkers)
        .aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);
  }

  private static AggregatedQuantities totalOf(String quantity) {
    return new AggregatedQuantities(
        Map.of(CUSTOMER, new DimensionUsage(Map.of(), new BigDecimal(quantity))), Map.of());
  }
}
