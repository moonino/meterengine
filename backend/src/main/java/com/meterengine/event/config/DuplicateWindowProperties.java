package com.meterengine.event.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

// size는 번호를 기억하는 시간이다. 비워 두면 창을 두지 않는다.
@ConfigurationProperties("meterengine.event.duplicate-window")
public record DuplicateWindowProperties(Duration size) {

  boolean isWindowOff() {
    return size == null;
  }
}
