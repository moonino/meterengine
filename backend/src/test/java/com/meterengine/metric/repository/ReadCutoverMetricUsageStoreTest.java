package com.meterengine.metric.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.entity.BillableMetric;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReadCutoverMetricUsageStoreTest {

  private static final OffsetDateTime START = OffsetDateTime.parse("2026-12-01T00:00Z");
  private static final OffsetDateTime END = OffsetDateTime.parse("2027-01-01T00:00Z");
  private static final OffsetDateTime RECEIVED_BEFORE = OffsetDateTime.parse("2026-12-30T03:00Z");
  private static final List<UUID> CUSTOMERS =
      List.of(UUID.fromString("00000000-0000-0000-0000-000000000001"));
  private static final AggregatedQuantities FROM_BEFORE_CUTOVER =
      new AggregatedQuantities(Map.of(), Map.of());
  private static final AggregatedQuantities FROM_AFTER_CUTOVER =
      new AggregatedQuantities(Map.of(), Map.of());
  private static final ReadCutoverSwitch CUT_OVER = () -> true;
  private static final ReadCutoverSwitch NOT_CUT_OVER = () -> false;

  private final BillableMetric metric = mock(BillableMetric.class);
  private final MetricUsageStore beforeCutover = mock(MetricUsageStore.class);
  private final MetricUsageStore afterCutover = mock(MetricUsageStore.class);

  @Test
  void 읽기를_전환하기_전에는_전환_전_저장소의_값으로_응답한다() {
    when(beforeCutover.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS))
        .thenReturn(FROM_BEFORE_CUTOVER);

    assertThat(aggregateWith(NOT_CUT_OVER)).isSameAs(FROM_BEFORE_CUTOVER);
  }

  @Test
  void 읽기를_전환하기_전에는_전환_뒤_저장소에_묻지_않는다() {
    aggregateWith(NOT_CUT_OVER);

    verifyNoInteractions(afterCutover);
  }

  @Test
  void 읽기를_전환한_뒤에는_전환_뒤_저장소의_값으로_응답한다() {
    when(afterCutover.aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS))
        .thenReturn(FROM_AFTER_CUTOVER);

    assertThat(aggregateWith(CUT_OVER)).isSameAs(FROM_AFTER_CUTOVER);
  }

  @Test
  void 읽기를_전환한_뒤에는_전환_전_저장소에_묻지_않는다() {
    aggregateWith(CUT_OVER);

    verifyNoInteractions(beforeCutover);
  }

  private AggregatedQuantities aggregateWith(ReadCutoverSwitch readCutoverSwitch) {
    return new ReadCutoverMetricUsageStore(beforeCutover, afterCutover, readCutoverSwitch)
        .aggregate(metric, START, END, RECEIVED_BEFORE, CUSTOMERS);
  }
}
