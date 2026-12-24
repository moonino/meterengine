package com.meterengine.global.redis;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class RedisGatewayTest {

  // 아무도 듣지 않는 포트다.
  private static final String UNREACHABLE_URL = "redis://127.0.0.1:1";
  private static final Duration TIME_TO_LIVE = Duration.ofMinutes(1);

  @Test
  void 주소만_받고_붙지_않아_Redis가_없어도_만들어진다() {
    RedisGateway.connect(UNREACHABLE_URL).close();
  }

  @Test
  void 붙지_못하면_찾을_때_무엇을_하다_실패했는지_담아_던진다() {
    try (RedisGateway redisGateway = RedisGateway.connect(UNREACHABLE_URL)) {
      assertThatThrownBy(() -> redisGateway.findExistingKeys(List.of("key-1", "key-2")))
          .isInstanceOf(DataAccessResourceFailureException.class)
          .hasMessageContaining("키 2개");
    }
  }

  @Test
  void 붙지_못하면_만들_때_무엇을_하다_실패했는지_담아_던진다() {
    try (RedisGateway redisGateway = RedisGateway.connect(UNREACHABLE_URL)) {
      assertThatThrownBy(() -> redisGateway.createAllIfAbsent(List.of("key-1"), TIME_TO_LIVE))
          .isInstanceOf(DataAccessResourceFailureException.class)
          .hasMessageContaining("키 1개");
    }
  }
}
