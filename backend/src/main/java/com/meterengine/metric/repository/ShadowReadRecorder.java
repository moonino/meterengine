package com.meterengine.metric.repository;

import com.meterengine.metric.dto.UsageDifference;
import com.meterengine.metric.entity.BillableMetric;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 그림자 조회의 결과를 남긴다. 읽는 곳을 옮겨도 되는지는 다름, 실패, 견줄 수 없음이 0인 구간으로 판단한다.
public class ShadowReadRecorder {

  static final String SHADOW_READ_COUNTER_NAME = "meterengine.metric.usage.shadow.read";
  static final String RESULT_TAG = "result";
  static final String SAME = "same";
  static final String DIFFERENT = "different";
  static final String FAILED = "failed";
  static final String UNCOMPUTABLE = "uncomputable";
  static final String SKIPPED = "skipped";
  static final String SETTLED = "settled";
  static final String ABANDONED = "abandoned";
  // 고객이 많은 지표가 통째로 갈리면 줄이 수천 개다. 어디서 갈렸는지 찾기 시작할 만큼만 로그에 둔다.
  private static final int LOGGED_DIFFERENCES = 10;

  private static final Logger logger = LoggerFactory.getLogger(ShadowReadRecorder.class);

  private final Counter same;
  private final Counter different;
  private final Counter failed;
  private final Counter uncomputable;
  private final Counter skipped;
  private final Counter settled;
  private final Counter abandoned;

  public ShadowReadRecorder(MeterRegistry meterRegistry) {
    this.same = counterOf(meterRegistry, SAME);
    this.different = counterOf(meterRegistry, DIFFERENT);
    this.failed = counterOf(meterRegistry, FAILED);
    this.uncomputable = counterOf(meterRegistry, UNCOMPUTABLE);
    this.skipped = counterOf(meterRegistry, SKIPPED);
    this.settled = counterOf(meterRegistry, SETTLED);
    this.abandoned = counterOf(meterRegistry, ABANDONED);
  }

  public void recordComparison(BillableMetric metric, List<UsageDifference> differences) {
    if (differences.isEmpty()) {
      same.increment();
      return;
    }
    different.increment();
    logger.warn(
        "그림자 조회가 다르다. {} 다른 줄 {}개, 앞의 {}개: {}",
        nameOf(metric),
        differences.size(),
        Math.min(differences.size(), LOGGED_DIFFERENCES),
        differences.stream().limit(LOGGED_DIFFERENCES).toList());
  }

  public void recordFailure(BillableMetric metric, RuntimeException shadowFailure) {
    failed.increment();
    logger.warn("그림자 조회를 견주지 못했다. {}", nameOf(metric), shadowFailure);
  }

  // 견주는 저장소가 틀린 값을 내는 대신 계산을 거절한 것이다. 고장(실패)과 섞으면 읽는 곳을 옮기기 전에 남은 일을 셀 수 없다.
  public void recordUncomputable(BillableMetric metric, UncomputableUsageException uncomputable) {
    this.uncomputable.increment();
    logger.info("그림자 조회를 견줄 수 없다. {}: {}", nameOf(metric), uncomputable.getMessage());
  }

  // 처음에는 달랐지만 다시 견주니 같다. 저장되던 이벤트가 만든 순간의 차이다. 같음과 따로 세어 얼마나 잦은지 본다.
  public void recordSettled() {
    settled.increment();
  }

  // 줄에서 기다리는 사이 단계가 바뀌어 견줄 까닭이 없어졌다. 일꾼이 모자라 건너뛴 것과 따로 센다.
  public void recordAbandoned() {
    abandoned.increment();
  }

  // 일꾼과 대기 줄이 찼을 때 난다. 그때 조회마다 로그를 남기면 밀린 서버를 더 누르므로 세기만 한다.
  public void recordSkipped() {
    skipped.increment();
  }

  // 식별자 객체를 그대로 찍으면 해시만 남아 어느 과금 미터인지 알 수 없다.
  private static String nameOf(BillableMetric metric) {
    return "과금 미터 %s(도입사 %s)".formatted(metric.getCode(), metric.getOrganizationId());
  }

  private static Counter counterOf(MeterRegistry meterRegistry, String result) {
    return Counter.builder(SHADOW_READ_COUNTER_NAME)
        .description("그림자 조회 한 번을 기준 저장소의 집계와 견준 결과")
        .tag(RESULT_TAG, result)
        .register(meterRegistry);
  }
}
