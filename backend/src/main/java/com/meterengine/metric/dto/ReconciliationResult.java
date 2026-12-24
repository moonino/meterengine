package com.meterengine.metric.dto;

// 두 저장소에서 낸 값을 단위(과금 미터와 달, 도입사의 환경과 달)마다 견준 결과를 센 것이다.
public record ReconciliationResult(
    int sameCount, int differentCount, int uncomputableCount, int failedCount) {

  public static final ReconciliationResult NOTHING_COMPARED = new ReconciliationResult(0, 0, 0, 0);
  public static final ReconciliationResult ONE_SAME = new ReconciliationResult(1, 0, 0, 0);
  public static final ReconciliationResult ONE_DIFFERENT = new ReconciliationResult(0, 1, 0, 0);
  public static final ReconciliationResult ONE_UNCOMPUTABLE = new ReconciliationResult(0, 0, 1, 0);
  public static final ReconciliationResult ONE_FAILED = new ReconciliationResult(0, 0, 0, 1);

  public ReconciliationResult plus(ReconciliationResult other) {
    return new ReconciliationResult(
        sameCount + other.sameCount,
        differentCount + other.differentCount,
        uncomputableCount + other.uncomputableCount,
        failedCount + other.failedCount);
  }
}
