package com.meterengine.event.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.meterengine.customer.api.CustomerDirectory;
import com.meterengine.event.dto.Event;
import com.meterengine.event.repository.EventReadStore;
import com.meterengine.event.repository.EventRepository;
import com.meterengine.global.error.InvalidRequestException;
import java.time.YearMonth;
import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class EventQueryServiceTest {

  private static final int MAX_EXPORT_ROWS = 10_000;
  private static final UUID ORGANIZATION_ID = UUID.randomUUID();
  private static final EventSearch SEARCH =
      EventSearch.resolve(YearMonth.of(2026, 12), null, null, null, null, null, null);

  private final EventReadStore eventReadStore = mock(EventReadStore.class);
  private final EventQueryService eventQueryService =
      new EventQueryService(
          mock(EventRepository.class),
          eventReadStore,
          mock(CustomerDirectory.class),
          JsonMapper.builder().build());

  @Test
  void 센_뒤에_이벤트가_늘어_상한을_넘으면_잘린_목록_대신_오류를_낸다() {
    when(eventReadStore.count(any(), any(), any(), any())).thenReturn((long) MAX_EXPORT_ROWS);
    storeReturns(MAX_EXPORT_ROWS + 1);

    assertThatThrownBy(() -> eventQueryService.export(ORGANIZATION_ID, null, SEARCH, null, false))
        .isInstanceOf(InvalidRequestException.class);
  }

  @Test
  void 상한과_같은_수의_이벤트는_모두_내보낸다() {
    when(eventReadStore.count(any(), any(), any(), any())).thenReturn((long) MAX_EXPORT_ROWS);
    storeReturns(MAX_EXPORT_ROWS);

    assertThat(eventQueryService.export(ORGANIZATION_ID, null, SEARCH, null, false))
        .hasSize(MAX_EXPORT_ROWS);
  }

  // 저장소처럼 달라고 한 행 수까지만 돌려준다.
  private void storeReturns(int storedRows) {
    when(eventReadStore.findPageWithoutProperties(any(), any(), any(), any(), anyInt(), anyInt()))
        .thenAnswer(
            invocation ->
                Collections.nCopies(
                    Math.min(storedRows, invocation.<Integer>getArgument(5)), mock(Event.class)));
  }
}
