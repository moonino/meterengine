package com.meterengine.event.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.boot.DefaultApplicationArguments;

class EventBackfillRunnerTest {

  private final EventBackfill eventBackfill = mock(EventBackfill.class);
  private final Runnable applicationExit = mock(Runnable.class);
  private final EventBackfillRunner eventBackfillRunner =
      new EventBackfillRunner(eventBackfill, applicationExit);

  @Test
  void 다_옮긴_뒤에_서버를_내린다() {
    eventBackfillRunner.run(new DefaultApplicationArguments());

    InOrder order = inOrder(eventBackfill, applicationExit);
    order.verify(eventBackfill).run();
    order.verify(applicationExit).run();
  }

  // 던진 채로 두면 서버가 실패로 끝나고, 쿠버네티스 Job이 실패를 알고 다시 돌린다.
  @Test
  void 옮기다_실패하면_정상으로_내리지_않고_던진다() {
    doThrow(new IllegalStateException("이중 쓰기가 꺼져 있다")).when(eventBackfill).run();

    assertThatThrownBy(() -> eventBackfillRunner.run(new DefaultApplicationArguments()))
        .isInstanceOf(IllegalStateException.class);
    verify(applicationExit, never()).run();
  }
}
