package com.meterengine.event.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.event.repository.DuplicateWindow;
import com.meterengine.event.repository.NoDuplicateWindow;
import com.meterengine.event.repository.RedisDuplicateWindow;
import com.meterengine.global.redis.RedisConfig;
import com.meterengine.global.redis.RedisProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class DuplicateWindowConfigTest {

  private static final String WINDOW_SIZE = "meterengine.event.duplicate-window.size";
  // 아무도 듣지 않는 포트다. 조립할 때 Redis에 붙지 않는다는 것도 함께 본다.
  private static final String UNREACHABLE_REDIS = "meterengine.redis.url=redis://127.0.0.1:1";

  private final ApplicationContextRunner contextRunner =
      new ApplicationContextRunner()
          .withUserConfiguration(
              BoundProperties.class, RedisConfig.class, DuplicateWindowConfig.class)
          .withPropertyValues(UNREACHABLE_REDIS);

  // application.properties가 환경 변수가 없을 때 빈 값을 준다.
  @Test
  void 창의_크기를_비워_두면_창을_두지_않는다() {
    contextRunner
        .withPropertyValues(WINDOW_SIZE + "=")
        .run(
            context ->
                assertThat(context.getBean(DuplicateWindow.class))
                    .isInstanceOf(NoDuplicateWindow.class));
  }

  @Test
  void 창의_크기를_주면_Redis에_기억한다() {
    contextRunner
        .withPropertyValues(WINDOW_SIZE + "=1h")
        .run(
            context ->
                assertThat(context.getBean(DuplicateWindow.class))
                    .isInstanceOf(RedisDuplicateWindow.class));
  }

  @Test
  void 창의_크기가_0이면_서버가_뜨지_않는다() {
    contextRunner
        .withPropertyValues(WINDOW_SIZE + "=0s")
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("0보다 커야 한다"));
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties({DuplicateWindowProperties.class, RedisProperties.class})
  static class BoundProperties {}
}
