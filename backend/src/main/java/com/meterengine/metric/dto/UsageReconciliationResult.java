package com.meterengine.metric.dto;

// 두 저장소의 사용량을 과금 미터마다 견준 결과를 센 것이다.
public record UsageReconciliationResult(
    int sameCount, int differentCount, int uncomputableCount, int failedCount) {

  public static final UsageReconciliationResult NOTHING_COMPARED =
      new UsageReconciliationResult(0, 0, 0, 0);
  public static final UsageReconciliationResult ONE_SAME =
      new UsageReconciliationResult(1, 0, 0, 0);
  public static final UsageReconciliationResult ONE_DIFFERENT =
      new UsageReconciliationResult(0, 1, 0, 0);
  public static final UsageReconciliationResult ONE_UNCOMPUTABLE =
      new UsageReconciliationResult(0, 0, 1, 0);
  public static final UsageReconciliationResult ONE_FAILED =
      new UsageReconciliationResult(0, 0, 0, 1);

  public UsageReconciliationResult plus(UsageReconciliationResult other) {
    return new UsageReconciliationResult(
        sameCount + other.sameCount,
        differentCount + other.differentCount,
        uncomputableCount + other.uncomputableCount,
        failedCount + other.failedCount);
  }
}
