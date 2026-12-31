package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReadCutoverEventReadStoreTest {

  private static final UUID ORGANIZATION_ID = UUID.randomUUID();

  private final EventReadStore beforeCutover = mock(EventReadStore.class);
  private final EventReadStore afterCutover = mock(EventReadStore.class);
  private final AtomicBoolean isCutOver = new AtomicBoolean();
  private final EventReadStore store =
      new ReadCutoverEventReadStore(beforeCutover, afterCutover, isCutOver::get);

  @BeforeEach
  void answerDifferently() {
    when(beforeCutover.findMonths(ORGANIZATION_ID)).thenReturn(List.of("before"));
    when(afterCutover.findMonths(ORGANIZATION_ID)).thenReturn(List.of("after"));
  }

  @Test
  void 전환하기_전에는_옛_저장소가_답한다() {
    assertThat(store.findMonths(ORGANIZATION_ID)).containsExactly("before");
  }

  @Test
  void 전환하면_다시_만들지_않아도_새_저장소가_답한다() {
    isCutOver.set(true);

    assertThat(store.findMonths(ORGANIZATION_ID)).containsExactly("after");
  }

  @Test
  void 되돌리면_옛_저장소가_다시_답한다() {
    isCutOver.set(true);
    isCutOver.set(false);

    assertThat(store.findMonths(ORGANIZATION_ID)).containsExactly("before");
  }
}
