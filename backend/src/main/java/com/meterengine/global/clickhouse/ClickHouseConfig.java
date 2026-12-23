package com.meterengine.global.clickhouse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ClickHouseConfig {

  // 만들 때는 서버에 붙지 않는다. 처음 질의할 때 붙으므로 ClickHouse를 쓰지 않는 단계에서는 없어도 서버가 뜬다.
  @Bean(destroyMethod = "close")
  ClickHouseGateway clickHouseGateway(ClickHouseProperties clickHouseProperties) {
    return ClickHouseGateway.connect(
        clickHouseProperties.url(),
        clickHouseProperties.username(),
        clickHouseProperties.password(),
        clickHouseProperties.database());
  }
}
