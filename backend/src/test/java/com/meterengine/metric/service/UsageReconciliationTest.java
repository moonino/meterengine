package com.meterengine.metric.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.DimensionUsage;
import com.meterengine.metric.dto.UsageReconciliationResult;
import com.meterengine.metric.entity.BillableMetric;
import com.meterengine.metric.repository.BillableMetricRepository;
import com.meterengine.metric.repository.MetricUsageStore;
import com.meterengine.metric.repository.UncomputableUsageException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UsageReconciliationTest {

  private static final UUID CUSTOMER = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final YearMonth DECEMBER = YearMonth.of(2026, 12);
  private static final OffsetDateTime DECEMBER_START =
      OffsetDateTime.parse("2026-12-01T00:00+09:00");
  private static final OffsetDateTime DECEMBER_END = OffsetDateTime.parse("2027-01-01T00:00+09:00");
  // 12월 사용량의 집계 마감 시각은 1월 2일 00:00 KST다.
  private static final OffsetDateTime DECEMBER_CUTOFF =
      OffsetDateTime.parse("2027-01-02T00:00+09:00");
  private static final OffsetDateTime DURING_DECEMBER =
      OffsetDateTime.parse("2026-12-25T04:35+09:00");
  private static final OffsetDateTime AFTER_DECEMBER_BEFORE_CUTOFF =
      OffsetDateTime.parse("2027-01-01T04:35+09:00");
  private static final OffsetDateTime AFTER_DECEMBER_CUTOFF =
      OffsetDateTime.parse("2027-01-05T04:35+09:00");
  private static final AggregatedQuantities THIRTY = totalOf("30");
  private static final AggregatedQuantities THIRTY_ONE = totalOf("31");

  private final BillableMetric metric = mock(BillableMetric.class);
  private final BillableMetric otherMetric = mock(BillableMetric.class);
  private final MetricUsageStore primary = mock(MetricUsageStore.class);
  private final MetricUsageStore shadow = mock(MetricUsageStore.class);
  private final BillableMetricRepository billableMetricRepository =
      mock(BillableMetricRepository.class);
  private final UsageReconciliation usageReconciliation =
      new UsageReconciliation(primary, shadow, billableMetricRepository);

  @Test
  void 두_저장소의_사용량이_같은_과금_미터는_같음으로_센다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));
    answers(primary, metric, THIRTY);
    answers(shadow, metric, THIRTY);

    assertThat(reconcileDuringDecember()).isEqualTo(new UsageReconciliationResult(1, 0, 0, 0));
  }

  @Test
  void 다른_줄이_있는_과금_미터는_다름으로_센다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));
    answers(primary, metric, THIRTY);
    answers(shadow, metric, THIRTY_ONE);

    assertThat(reconcileDuringDecember()).isEqualTo(new UsageReconciliationResult(0, 1, 0, 0));
  }

  // 견주는 저장소가 틀린 값을 내는 대신 계산을 거절한 것은 고장과 따로 센다.
  @Test
  void 계산을_거절한_과금_미터는_견줄_수_없음으로_센다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));
    answers(primary, metric, THIRTY);
    when(shadow.aggregate(eq(metric), any(), any(), any(), any()))
        .thenThrow(new UncomputableUsageException("범위를 넘는 숫자"));

    assertThat(reconcileDuringDecember()).isEqualTo(new UsageReconciliationResult(0, 0, 1, 0));
  }

  @Test
  void 조회가_실패한_과금_미터는_실패로_센다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));
    answers(primary, metric, THIRTY);
    when(shadow.aggregate(eq(metric), any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("ClickHouse가 답하지 않는다"));

    assertThat(reconcileDuringDecember()).isEqualTo(new UsageReconciliationResult(0, 0, 0, 1));
  }

  @Test
  void 한_과금_미터가_실패해도_나머지를_견준다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric, otherMetric));
    when(primary.aggregate(eq(metric), any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("PostgreSQL이 답하지 않는다"));
    answers(primary, otherMetric, THIRTY);
    answers(shadow, otherMetric, THIRTY);

    assertThat(reconcileDuringDecember()).isEqualTo(new UsageReconciliationResult(1, 0, 0, 1));
  }

  @Test
  void 끝나지_않은_달은_달의_시작부터_견주는_시각까지_발생한_이벤트를_견준다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));

    reconcileDuringDecember();

    verify(primary).aggregate(eq(metric), eq(DECEMBER_START), eq(DURING_DECEMBER), any(), any());
    verify(shadow).aggregate(eq(metric), eq(DECEMBER_START), eq(DURING_DECEMBER), any(), any());
  }

  @Test
  void 끝난_달은_달의_끝까지_발생한_이벤트를_견준다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));

    usageReconciliation.reconcile(DECEMBER, AFTER_DECEMBER_BEFORE_CUTOFF);

    verify(shadow).aggregate(eq(metric), eq(DECEMBER_START), eq(DECEMBER_END), any(), any());
  }

  // 방금 받은 이벤트는 한쪽에만 들어가 있을 수 있다. 두 저장소에 같은 시각을 줘야 같은 이벤트를 센다.
  @Test
  void 견주는_시각_전에_받은_이벤트만_견준다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));

    usageReconciliation.reconcile(DECEMBER, AFTER_DECEMBER_BEFORE_CUTOFF);

    verify(primary).aggregate(eq(metric), any(), any(), eq(AFTER_DECEMBER_BEFORE_CUTOFF), any());
    verify(shadow).aggregate(eq(metric), any(), any(), eq(AFTER_DECEMBER_BEFORE_CUTOFF), any());
  }

  // 마감 뒤에 받은 이벤트는 청구에 들어가지 않는다. 청구가 쓰는 것과 같은 사용량을 견준다.
  @Test
  void 집계_마감_시각이_지난_달은_마감_시각_전에_받은_이벤트만_견준다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));

    usageReconciliation.reconcile(DECEMBER, AFTER_DECEMBER_CUTOFF);

    verify(shadow).aggregate(eq(metric), any(), any(), eq(DECEMBER_CUTOFF), any());
  }

  @Test
  void 고객을_가리지_않고_견준다() {
    when(billableMetricRepository.findAll()).thenReturn(List.of(metric));

    reconcileDuringDecember();

    verify(primary).aggregate(eq(metric), any(), any(), any(), isNull());
    verify(shadow).aggregate(eq(metric), any(), any(), any(), isNull());
  }

  private UsageReconciliationResult reconcileDuringDecember() {
    return usageReconciliation.reconcile(DECEMBER, DURING_DECEMBER);
  }

  private static void answers(
      MetricUsageStore store, BillableMetric metric, AggregatedQuantities quantities) {
    when(store.aggregate(eq(metric), any(), any(), any(), any())).thenReturn(quantities);
  }

  private static AggregatedQuantities totalOf(String quantity) {
    return new AggregatedQuantities(
        Map.of(CUSTOMER, new DimensionUsage(Map.of(), new BigDecimal(quantity))), Map.of());
  }
}
