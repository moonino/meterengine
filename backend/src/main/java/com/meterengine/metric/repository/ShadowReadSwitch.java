package com.meterengine.metric.repository;

// 그림자 조회를 할 때인지 답한다. 전환 단계가 정하고, 조립하는 곳이 이어 준다.
public interface ShadowReadSwitch {
  boolean isOn();
}
