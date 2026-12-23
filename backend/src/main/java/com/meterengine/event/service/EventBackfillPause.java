package com.meterengine.event.service;

// 옮기는 작업이 묶음 사이에 쉬는 일이다. 쉬는 길이로 옮기는 속도를 묶는다.
@FunctionalInterface
public interface EventBackfillPause {

  void rest();
}
