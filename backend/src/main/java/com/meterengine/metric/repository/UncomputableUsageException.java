package com.meterengine.metric.repository;

// 이 저장소가 계산할 수 없는 집계를 물었을 때 던진다. 틀린 값을 돌려주지 않으려는 것이다.
public class UncomputableUsageException extends RuntimeException {

  public UncomputableUsageException(String reason) {
    super(reason);
  }
}
