package com.meterengine.global.redis;

import io.lettuce.core.KeyValue;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.springframework.dao.DataAccessResourceFailureException;

// Redis 클라이언트 라이브러리를 부르는 한곳이다. 다른 코드는 이 클래스만 쓴다.
public class RedisGateway implements AutoCloseable {

  // 답이 이보다 늦으면 실패로 본다. 부른 쪽이 묶음을 다시 처리한다.
  private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(3);
  private static final String NO_VALUE = "";

  private final RedisClient redisClient;
  private StatefulRedisConnection<String, String> connection;

  private RedisGateway(RedisClient redisClient) {
    this.redisClient = redisClient;
  }

  // 만들 때는 서버에 붙지 않는다. 처음 부를 때 붙으므로 Redis를 쓰지 않는 서버는 Redis가 없어도 뜬다.
  public static RedisGateway connect(String url) {
    RedisURI redisUri = RedisURI.create(url);
    redisUri.setTimeout(COMMAND_TIMEOUT);
    return new RedisGateway(RedisClient.create(redisUri));
  }

  public Set<String> findExistingKeys(List<String> keys) {
    if (keys.isEmpty()) {
      return Set.of();
    }
    try {
      return connection().sync().mget(keys.toArray(String[]::new)).stream()
          .filter(KeyValue::hasValue)
          .map(KeyValue::getKey)
          .collect(Collectors.toSet());
    } catch (RedisException failure) {
      throw new DataAccessResourceFailureException("Redis에서 키 " + keys.size() + "개 찾기 실패", failure);
    }
  }

  // 없는 키만 값 없이 만든다. 만든 때부터 timeToLive가 지나면 Redis가 지운다.
  public void createAllIfAbsent(List<String> keys, Duration timeToLive) {
    try {
      RedisAsyncCommands<String, String> commands = connection().async();
      SetArgs onlyIfAbsent = SetArgs.Builder.nx().px(timeToLive);
      // 답을 기다리지 않고 이어서 보내 왕복을 한 번으로 줄인다.
      List<RedisFuture<String>> answers =
          keys.stream().map(key -> commands.set(key, NO_VALUE, onlyIfAbsent)).toList();
      if (!LettuceFutures.awaitAll(
          COMMAND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS, answers.toArray(RedisFuture[]::new))) {
        throw new DataAccessResourceFailureException(
            "Redis에 키 " + keys.size() + "개 만들기가 " + COMMAND_TIMEOUT + " 안에 끝나지 않음");
      }
    } catch (RedisException failure) {
      throw new DataAccessResourceFailureException("Redis에 키 " + keys.size() + "개 만들기 실패", failure);
    }
  }

  private synchronized StatefulRedisConnection<String, String> connection() {
    if (connection == null) {
      connection = redisClient.connect();
    }
    return connection;
  }

  @Override
  public synchronized void close() {
    if (connection != null) {
      connection.close();
    }
    redisClient.shutdown();
  }
}
