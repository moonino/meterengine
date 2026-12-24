package com.meterengine.metric.repository;

// 그림자 조회의 견주기를 응답 뒤에서 한다. 받을 자리가 없으면 RejectedExecutionException을 던진다.
public interface ShadowReadWorkers {
  void submit(Runnable comparison);
}
