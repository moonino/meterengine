package com.meterengine.event.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.customer.api.CustomerDirectory;
import com.meterengine.customer.api.CustomerKey;
import com.meterengine.event.client.EventDeadLetterPublisher;
import com.meterengine.event.dto.EventIngestMessage;
import com.meterengine.event.dto.EventIngestRecord;
import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.event.repository.DuplicateWindow;
import com.meterengine.event.repository.EventRejectionRepository;
import com.meterengine.event.repository.EventStore;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class EventConsumeServiceTest {

  private static final Instant STORED_AT = Instant.parse("2026-11-11T03:00:00Z");
  private static final Duration STORAGE_DELAY = Duration.ofSeconds(7);

  @Mock private EventStore eventStore;
  @Mock private DuplicateWindow duplicateWindow;
  @Mock private EventRejectionRepository eventRejectionRepository;
  @Mock private CustomerDirectory customerDirectory;
  @Mock private EventDeadLetterPublisher eventDeadLetterPublisher;
  @Mock private PlatformTransactionManager platformTransactionManager;

  private final JsonMapper jsonMapper = JsonMapper.builder().build();
  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final UUID organizationId = UUID.randomUUID();
  private final UUID customerId = UUID.randomUUID();

  private EventConsumeService eventConsumeService;

  @BeforeEach
  void setUp() {
    eventConsumeService =
        new EventConsumeService(
            eventStore,
            duplicateWindow,
            eventRejectionRepository,
            customerDirectory,
            eventDeadLetterPublisher,
            new EventConsumeMetrics(meterRegistry),
            jsonMapper,
            platformTransactionManager,
            Clock.fixed(STORED_AT, ZoneOffset.UTC));
  }

  // DLQ로 보내고 넘어가면 DB가 죽은 동안의 이벤트가 전부 DLQ에 쌓인다. 던져서 같은 묶음을 다시 읽게 한다.
  @Test
  void DB가_답하지_않으면_DLQ로_보내지_않고_던진다() {
    when(eventStore.findExistingTransactionKeys(any()))
        .thenThrow(new QueryTimeoutException("statement timeout"));

    assertThatThrownBy(() -> eventConsumeService.consume(List.of(eventIngestRecord())))
        .isInstanceOf(QueryTimeoutException.class);
    verifyNoInteractions(eventDeadLetterPublisher);
  }

  // 수집 서버가 202로 답한 때부터 DB에 들어간 때까지가 도입사가 조회에서 겪는 지연이다.
  @Test
  void 저장한_이벤트마다_접수부터_저장까지_걸린_시간을_남긴다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.insertAllMessagesIfAbsent(any()))
        .thenReturn(List.of(EventTransactionKey.of(message(organizationId))));

    eventConsumeService.consume(List.of(eventIngestRecord()));

    assertThat(storageDelayTimer().count()).isEqualTo(1);
    assertThat(storageDelayTimer().totalTime(TimeUnit.SECONDS))
        .isEqualTo(STORAGE_DELAY.toSeconds());
  }

  // 이미 있던 이벤트는 이번에 저장한 것이 아니라서, 넣으면 다시 읽을 때마다 지연이 길게 찍힌다.
  @Test
  void 중복은_저장_지연을_남기지_않는다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.insertAllMessagesIfAbsent(any())).thenReturn(List.of());

    eventConsumeService.consume(List.of(eventIngestRecord()));

    assertThat(storageDelayTimer().count()).isZero();
  }

  // 도입사마다 따로 물으면 쿼리가 묶음에 든 도입사 수만큼 늘어 저장이 느려진다.
  @Test
  void 도입사가_섞인_묶음도_쿼리를_한_번씩만_보낸다() {
    eventConsumeService.consume(
        List.of(
            eventIngestRecord(message(organizationId)),
            eventIngestRecord(message(UUID.randomUUID()))));

    verify(eventStore, times(1)).findExistingTransactionKeys(any());
    verify(customerDirectory, times(1)).active(any());
    verify(eventStore, times(1)).insertAllMessagesIfAbsent(any());
  }

  // 창이 기억한 번호는 저장소가 이미 받은 것이다. 저장소에 다시 묻지 않아야 창을 두는 값을 한다.
  @Test
  void 창이_기억한_번호는_저장소에_묻지_않고_중복으로_센다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(duplicateWindow.findRemembered(any())).thenReturn(List.of(transactionKey()));

    eventConsumeService.consume(List.of(eventIngestRecord()));

    verify(eventStore).findExistingTransactionKeys(List.of());
    verify(eventStore).insertAllMessagesIfAbsent(List.of());
    assertThat(duplicateCount()).isEqualTo(1);
  }

  @Test
  void 창이_가려낸_중복을_따로_센다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(duplicateWindow.findRemembered(any())).thenReturn(List.of(transactionKey()));

    eventConsumeService.consume(List.of(eventIngestRecord()));

    assertThat(windowDuplicateCount(EventConsumeMetrics.CAUGHT)).isEqualTo(1);
    assertThat(windowDuplicateCount(EventConsumeMetrics.MISSED)).isZero();
  }

  // 창이 놓친 수가 창의 크기를 정하는 근거다.
  @Test
  void 창이_놓치고_저장소가_가려낸_중복을_따로_센다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.findExistingTransactionKeys(any())).thenReturn(List.of(transactionKey()));

    eventConsumeService.consume(List.of(eventIngestRecord()));

    assertThat(windowDuplicateCount(EventConsumeMetrics.MISSED)).isEqualTo(1);
    assertThat(windowDuplicateCount(EventConsumeMetrics.CAUGHT)).isZero();
  }

  // 창을 두어도 중복의 합계는 가려낸 곳과 무관하게 모두 센다. 운영 화면과 경보가 이 합계를 본다.
  @Test
  void 저장소가_가려낸_중복도_중복의_합계에_센다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.findExistingTransactionKeys(any())).thenReturn(List.of(transactionKey()));

    eventConsumeService.consume(List.of(eventIngestRecord()));

    assertThat(duplicateCount()).isEqualTo(1);
  }

  // 커밋 전에 기억하면 커밋이 실패했을 때 저장하지 않은 번호가 창에 남아, 다시 읽은 이벤트를 중복으로 버린다.
  @Test
  void 저장한_번호를_커밋한_뒤에_창에_기억한다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.insertAllMessagesIfAbsent(any())).thenReturn(List.of(transactionKey()));

    eventConsumeService.consume(List.of(eventIngestRecord()));

    InOrder commitThenRemember = inOrder(platformTransactionManager, duplicateWindow);
    commitThenRemember.verify(platformTransactionManager).commit(any());
    commitThenRemember.verify(duplicateWindow).remember(List.of(transactionKey()));
    verify(duplicateWindow, times(1)).remember(any());
  }

  // 묻는 때와 넣는 때 사이에 다른 스레드가 같은 번호를 넣으면 넣을 때 알게 된다.
  @Test
  void 넣을_때_저장소가_이미_있다고_한_번호도_창이_놓친_중복으로_센다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.insertAllMessagesIfAbsent(any())).thenReturn(List.of());

    eventConsumeService.consume(List.of(eventIngestRecord()));

    assertThat(windowDuplicateCount(EventConsumeMetrics.MISSED)).isEqualTo(1);
  }

  @Test
  void 묶음이_제약에_걸려_한_건씩_다시_넣어도_저장한_번호를_기억한다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.insertAllMessagesIfAbsent(any()))
        .thenThrow(new DataIntegrityViolationException("check constraint"))
        .thenReturn(List.of(transactionKey()));

    eventConsumeService.consume(List.of(eventIngestRecord()));

    verify(duplicateWindow).remember(List.of(transactionKey()));
  }

  @Test
  void 묶음이_제약에_걸려_한_건씩_다시_넣어도_창이_가려낸_중복을_센다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(duplicateWindow.findRemembered(any())).thenReturn(List.of(transactionKey()));
    when(eventStore.insertAllMessagesIfAbsent(any()))
        .thenThrow(new DataIntegrityViolationException("check constraint"))
        .thenReturn(List.of());

    eventConsumeService.consume(List.of(eventIngestRecord()));

    assertThat(windowDuplicateCount(EventConsumeMetrics.CAUGHT)).isEqualTo(1);
  }

  @Test
  void 저장소가_이미_있다고_한_번호는_창에_기억하지_않는다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.insertAllMessagesIfAbsent(any())).thenReturn(List.of());

    eventConsumeService.consume(List.of(eventIngestRecord()));

    verify(duplicateWindow).remember(List.of());
  }

  @Test
  void 저장이_던지면_창에_기억하지_않는다() {
    when(customerDirectory.active(any())).thenReturn(Map.of(customerKey(), true));
    when(eventStore.insertAllMessagesIfAbsent(any()))
        .thenThrow(new QueryTimeoutException("statement timeout"));

    assertThatThrownBy(() -> eventConsumeService.consume(List.of(eventIngestRecord())))
        .isInstanceOf(QueryTimeoutException.class);
    verify(duplicateWindow, never()).remember(any());
  }

  // 창 없이 저장하면 창이 돌아온 뒤 그동안의 번호를 모른다. 던져서 같은 묶음을 다시 읽게 한다.
  @Test
  void 창이_답하지_않으면_저장하지_않고_던진다() {
    when(duplicateWindow.findRemembered(any()))
        .thenThrow(new DataAccessResourceFailureException("Redis에서 키 1개 찾기 실패"));

    assertThatThrownBy(() -> eventConsumeService.consume(List.of(eventIngestRecord())))
        .isInstanceOf(DataAccessResourceFailureException.class);
    verify(eventStore, never()).insertAllMessagesIfAbsent(any());
    verifyNoInteractions(eventDeadLetterPublisher);
  }

  private EventTransactionKey transactionKey() {
    return EventTransactionKey.of(message(organizationId));
  }

  private double duplicateCount() {
    return meterRegistry
        .get(EventConsumeMetrics.CONSUME_COUNTER_NAME)
        .tag(EventConsumeMetrics.RESULT_TAG, EventConsumeMetrics.DUPLICATE)
        .counter()
        .count();
  }

  private double windowDuplicateCount(String result) {
    return meterRegistry
        .get(EventConsumeMetrics.WINDOW_DUPLICATE_COUNTER_NAME)
        .tag(EventConsumeMetrics.RESULT_TAG, result)
        .counter()
        .count();
  }

  private CustomerKey customerKey() {
    return new CustomerKey(organizationId, null, customerId);
  }

  private Timer storageDelayTimer() {
    return meterRegistry.get(EventConsumeMetrics.STORAGE_DELAY_TIMER_NAME).timer();
  }

  private EventIngestRecord eventIngestRecord() {
    return eventIngestRecord(message(organizationId));
  }

  private EventIngestRecord eventIngestRecord(EventIngestMessage message) {
    return new EventIngestRecord(message.key(), jsonMapper.writeValueAsBytes(message), Map.of());
  }

  private EventIngestMessage message(UUID messageOrganizationId) {
    return new EventIngestMessage(
        EventIngestMessage.CURRENT_SCHEMA_VERSION,
        messageOrganizationId,
        null,
        "tx-1",
        customerId,
        "api_call",
        Map.of(),
        OffsetDateTime.now(),
        STORED_AT.minus(STORAGE_DELAY),
        UUID.randomUUID(),
        "api_key",
        UUID.randomUUID());
  }
}
