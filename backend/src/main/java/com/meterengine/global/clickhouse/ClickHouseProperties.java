package com.meterengine.global.clickhouse;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("meterengine.clickhouse")
public record ClickHouseProperties(String url, String username, String password, String database) {}
