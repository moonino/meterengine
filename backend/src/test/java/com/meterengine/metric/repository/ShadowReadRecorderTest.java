package com.meterengine.metric.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.meterengine.metric.dto.UsageDifference;
import com.meterengine.metric.entity.BillableMetric;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class ShadowReadRecorderTest {

  private static final String METRIC_CODE = "input-tokens";
  private static final UUID ORGANIZATION = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

  private static final UsageDifference DIFFERENCE =
      new UsageDifference(UUID.randomUUID(), UsageComparison.CUSTOMER_TOTAL, "30", "31");

  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final ShadowReadRecorder recorder = new ShadowReadRecorder(meterRegistry);
  private final BillableMetric metric = mock(BillableMetric.class);

  @BeforeEach
  void nameMetric() {
    when(metric.getCode()).thenReturn(METRIC_CODE);
    when(metric.getOrganizationId()).thenReturn(ORGANIZATION);
  }

  @Test
  void 다른_줄이_없는_조회는_같음으로_센다() {
    recorder.recordComparison(metric, List.of());

    assertThat(countOf(ShadowReadRecorder.SAME)).isEqualTo(1);
    assertThat(countOf(ShadowReadRecorder.DIFFERENT)).isZero();
  }

  @Test
  void 다른_줄이_있는_조회는_줄_수와_무관하게_다름_한_번으로_센다() {
    recorder.recordComparison(metric, List.of(DIFFERENCE, DIFFERENCE));

    assertThat(countOf(ShadowReadRecorder.DIFFERENT)).isEqualTo(1);
    assertThat(countOf(ShadowReadRecorder.SAME)).isZero();
  }

  @Test
  void 견주지_못한_조회는_실패로_센다() {
    recorder.recordFailure(metric, new IllegalStateException("ClickHouse가 답하지 않는다"));

    assertThat(countOf(ShadowReadRecorder.FAILED)).isEqualTo(1);
  }

  @Test
  void 견주는_저장소가_계산하지_못한_조회는_실패가_아니라_견줄_수_없음으로_센다() {
    recorder.recordUncomputable(metric, new UncomputableUsageException("아직 계산하지 않는 집계다"));

    assertThat(countOf(ShadowReadRecorder.UNCOMPUTABLE)).isEqualTo(1);
    assertThat(countOf(ShadowReadRecorder.FAILED)).isZero();
  }

  @Test
  void 일꾼이_받지_못한_조회는_건너뜀으로_센다() {
    recorder.recordSkipped();

    assertThat(countOf(ShadowReadRecorder.SKIPPED)).isEqualTo(1);
  }

  @Test
  void 다시_견줘_같아진_조회는_다름이_아니라_가라앉음으로_센다() {
    recorder.recordSettled();

    assertThat(countOf(ShadowReadRecorder.SETTLED)).isEqualTo(1);
    assertThat(countOf(ShadowReadRecorder.DIFFERENT)).isZero();
  }

  @Test
  void 읽는_곳이_바뀌어_버린_견주기는_건너뜀과_따로_센다() {
    recorder.recordAbandoned();

    assertThat(countOf(ShadowReadRecorder.ABANDONED)).isEqualTo(1);
    assertThat(countOf(ShadowReadRecorder.SKIPPED)).isZero();
  }

  @Test
  void 다르다는_로그에_과금_미터의_코드와_도입사를_남긴다(CapturedOutput output) {
    recorder.recordComparison(metric, List.of(DIFFERENCE));

    assertThat(output).contains(METRIC_CODE).contains(ORGANIZATION.toString());
  }

  @Test
  void 견주지_못했다는_로그에_과금_미터의_코드와_도입사를_남긴다(CapturedOutput output) {
    recorder.recordFailure(metric, new IllegalStateException("ClickHouse가 답하지 않는다"));

    assertThat(output).contains(METRIC_CODE).contains(ORGANIZATION.toString());
  }

  @Test
  void 견줄_수_없다는_로그에_과금_미터의_코드와_도입사를_남긴다(CapturedOutput output) {
    recorder.recordUncomputable(metric, new UncomputableUsageException("아직 계산하지 않는 집계다"));

    assertThat(output).contains(METRIC_CODE).contains(ORGANIZATION.toString());
  }

  private double countOf(String result) {
    return meterRegistry
        .get(ShadowReadRecorder.SHADOW_READ_COUNTER_NAME)
        .tag(ShadowReadRecorder.RESULT_TAG, result)
        .counter()
        .count();
  }
}
