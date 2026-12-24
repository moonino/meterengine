package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.event.dto.EventTransactionKey;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NoDuplicateWindowTest {

  @Test
  void 기억하라고_한_번호도_기억하지_않는다() {
    DuplicateWindow window = new NoDuplicateWindow();
    EventTransactionKey stored =
        new EventTransactionKey(UUID.randomUUID(), UUID.randomUUID(), "tx-1");

    window.remember(List.of(stored));

    assertThat(window.findRemembered(List.of(stored))).isEmpty();
  }
}
