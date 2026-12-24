package com.meterengine.event.config;

import com.meterengine.event.repository.DuplicateWindow;
import com.meterengine.event.repository.NoDuplicateWindow;
import com.meterengine.event.repository.RedisDuplicateWindow;
import com.meterengine.global.redis.RedisGateway;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class DuplicateWindowConfig {

  // 창을 두지 않으면 컨슈머는 Redis를 부르지 않고 중복을 저장소로만 가린다.
  @Bean
  DuplicateWindow duplicateWindow(
      DuplicateWindowProperties duplicateWindowProperties, RedisGateway redisGateway) {
    if (duplicateWindowProperties.isWindowOff()) {
      return new NoDuplicateWindow();
    }
    return new RedisDuplicateWindow(redisGateway, duplicateWindowProperties.size());
  }
}
