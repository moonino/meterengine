package com.meterengine.global.redis;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class RedisConfig {

  // 만들 때는 서버에 붙지 않는다. 처음 부를 때 붙으므로 Redis를 쓰지 않는 서버는 Redis가 없어도 뜬다.
  @Bean(destroyMethod = "close")
  RedisGateway redisGateway(RedisProperties redisProperties) {
    return RedisGateway.connect(redisProperties.url());
  }
}
