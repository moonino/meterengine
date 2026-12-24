package com.meterengine.global.redis;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("meterengine.redis")
public record RedisProperties(String url) {}
