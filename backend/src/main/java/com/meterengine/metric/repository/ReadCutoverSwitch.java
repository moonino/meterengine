package com.meterengine.metric.repository;

// 읽는 곳을 옮긴 뒤인지 답한다. 전환 단계가 정하고, 조립하는 곳이 이어 준다.
public interface ReadCutoverSwitch {

  boolean isOn();
}
