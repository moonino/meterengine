package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.global.redis.RedisGateway;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;

class RedisDuplicateWindowTest {

  private static final int REDIS_PORT = 6379;
  private static final Duration LONG_WINDOW = Duration.ofMinutes(10);
  private static final Duration SHORT_WINDOW = Duration.ofMillis(200);
  private static final Duration LONGER_THAN_SHORT_WINDOW = Duration.ofMillis(500);
  // 다시 기억한 때부터 세면 아직 남아 있고, 처음 기억한 때부터 세면 지나 있는 시각을 고른다.
  private static final Duration RENEWAL_WINDOW = Duration.ofMillis(1000);
  private static final Duration BEFORE_RENEWAL = Duration.ofMillis(600);
  private static final Duration AFTER_RENEWAL = Duration.ofMillis(600);
  private static final int MANY_KEYS = 5000;

  private static final GenericContainer<?> REDIS =
      new GenericContainer<>("redis:8.12.2").withExposedPorts(REDIS_PORT);
  private static RedisGateway redisGateway;

  @BeforeAll
  static void startRedis() {
    REDIS.start();
    redisGateway =
        RedisGateway.connect("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(REDIS_PORT));
  }

  @AfterAll
  static void stopRedis() {
    redisGateway.close();
    REDIS.stop();
  }

  @Test
  void 기억한_번호를_창_안에서_찾는다() {
    DuplicateWindow window = windowOf(LONG_WINDOW);
    EventTransactionKey stored = newKey("tx-1");
    window.remember(List.of(stored));

    assertThat(window.findRemembered(List.of(stored))).containsExactly(stored);
  }

  @Test
  void 기억하지_않은_번호는_찾지_않는다() {
    DuplicateWindow window = windowOf(LONG_WINDOW);
    EventTransactionKey stored = newKey("tx-1");
    EventTransactionKey unseen =
        new EventTransactionKey(stored.organizationId(), stored.environmentScopeId(), "tx-2");
    window.remember(List.of(stored));

    assertThat(window.findRemembered(List.of(unseen, stored))).containsExactly(stored);
  }

  @Test
  void 번호가_같아도_도입사가_다르면_다른_번호다() {
    DuplicateWindow window = windowOf(LONG_WINDOW);
    EventTransactionKey stored = newKey("tx-1");
    EventTransactionKey ofAnotherOrganization =
        new EventTransactionKey(UUID.randomUUID(), stored.environmentScopeId(), "tx-1");
    window.remember(List.of(stored));

    assertThat(window.findRemembered(List.of(ofAnotherOrganization))).isEmpty();
  }

  @Test
  void 번호가_같아도_환경이_다르면_다른_번호다() {
    DuplicateWindow window = windowOf(LONG_WINDOW);
    EventTransactionKey stored = newKey("tx-1");
    EventTransactionKey ofAnotherEnvironment =
        new EventTransactionKey(stored.organizationId(), UUID.randomUUID(), "tx-1");
    window.remember(List.of(stored));

    assertThat(window.findRemembered(List.of(ofAnotherEnvironment))).isEmpty();
  }

  @Test
  void 창이_지나면_잊는다() throws InterruptedException {
    DuplicateWindow window = windowOf(SHORT_WINDOW);
    EventTransactionKey stored = newKey("tx-1");
    window.remember(List.of(stored));

    Thread.sleep(LONGER_THAN_SHORT_WINDOW);

    assertThat(window.findRemembered(List.of(stored))).isEmpty();
  }

  @Test
  void 다시_기억해도_처음_기억한_때부터_창을_센다() throws InterruptedException {
    DuplicateWindow window = windowOf(RENEWAL_WINDOW);
    EventTransactionKey stored = newKey("tx-1");
    window.remember(List.of(stored));
    Thread.sleep(BEFORE_RENEWAL);

    window.remember(List.of(stored));
    Thread.sleep(AFTER_RENEWAL);

    assertThat(window.findRemembered(List.of(stored))).isEmpty();
  }

  @Test
  void 구분자와_한글과_공백이_든_번호도_기억한다() {
    DuplicateWindow window = windowOf(LONG_WINDOW);
    EventTransactionKey stored = newKey("주문:2026 12\n첫째");
    window.remember(List.of(stored));

    assertThat(window.findRemembered(List.of(stored))).containsExactly(stored);
  }

  @Test
  void 한_번에_번호_수천_개를_기억하고_찾는다() {
    DuplicateWindow window = windowOf(LONG_WINDOW);
    UUID organizationId = UUID.randomUUID();
    UUID environmentScopeId = UUID.randomUUID();
    List<EventTransactionKey> stored =
        IntStream.range(0, MANY_KEYS)
            .mapToObj(
                number ->
                    new EventTransactionKey(organizationId, environmentScopeId, "tx-" + number))
            .toList();
    window.remember(stored);

    assertThat(window.findRemembered(stored)).containsExactlyElementsOf(stored);
  }

  @Test
  void 번호_없이_물으면_빈_목록을_준다() {
    assertThat(windowOf(LONG_WINDOW).findRemembered(List.of())).isEmpty();
  }

  @Test
  void 번호_없이_기억하라고_해도_실패하지_않는다() {
    DuplicateWindow window = windowOf(LONG_WINDOW);

    window.remember(List.of());

    assertThat(window.findRemembered(List.of(newKey("tx-1")))).isEmpty();
  }

  @Test
  void 창의_크기가_0이면_만들지_않는다() {
    assertThatThrownBy(() -> windowOf(Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("PT0S");
  }

  private static DuplicateWindow windowOf(Duration windowSize) {
    return new RedisDuplicateWindow(redisGateway, windowSize);
  }

  private static EventTransactionKey newKey(String transactionId) {
    return new EventTransactionKey(UUID.randomUUID(), UUID.randomUUID(), transactionId);
  }
}
