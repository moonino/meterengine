package com.meterengine.event.repository;

import com.meterengine.event.dto.EventTransactionKey;
import com.meterengine.global.redis.RedisGateway;
import java.time.Duration;
import java.util.List;
import java.util.Set;

// 번호 하나가 Redis의 키 하나다. 값은 두지 않는다. 키의 만료 시간이 창의 크기다.
public class RedisDuplicateWindow implements DuplicateWindow {

  private static final String KEY_PREFIX = "dup";
  // 도입사와 환경은 길이가 정해진 UUID라 번호에 구분자가 들어 있어도 다른 키와 겹치지 않는다.
  private static final String KEY_SEPARATOR = ":";

  private final RedisGateway redisGateway;
  private final Duration windowSize;

  public RedisDuplicateWindow(RedisGateway redisGateway, Duration windowSize) {
    if (windowSize.isZero() || windowSize.isNegative()) {
      throw new IllegalArgumentException("중복 확인 창의 크기는 0보다 커야 한다: " + windowSize);
    }
    this.redisGateway = redisGateway;
    this.windowSize = windowSize;
  }

  @Override
  public List<EventTransactionKey> findRemembered(List<EventTransactionKey> transactionKeys) {
    Set<String> existingKeys =
        redisGateway.findExistingKeys(
            transactionKeys.stream().map(RedisDuplicateWindow::redisKey).toList());
    return transactionKeys.stream()
        .filter(transactionKey -> existingKeys.contains(redisKey(transactionKey)))
        .toList();
  }

  @Override
  public void remember(List<EventTransactionKey> transactionKeys) {
    redisGateway.createAllIfAbsent(
        transactionKeys.stream().map(RedisDuplicateWindow::redisKey).toList(), windowSize);
  }

  private static String redisKey(EventTransactionKey transactionKey) {
    return String.join(
        KEY_SEPARATOR,
        KEY_PREFIX,
        transactionKey.organizationId().toString(),
        transactionKey.environmentScopeId().toString(),
        transactionKey.transactionId());
  }
}
