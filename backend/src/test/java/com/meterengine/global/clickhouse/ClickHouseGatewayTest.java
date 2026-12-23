package com.meterengine.global.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.clickhouse.ClickHouseContainer;

class ClickHouseGatewayTest {

  private static final String OTHER_DATABASE = "other";
  private static final String NOTE_TABLE_COLUMNS = "(text String) ENGINE = MergeTree ORDER BY text";
  private static final String FIND_NOTES = "SELECT text FROM note";

  private static final ClickHouseContainer CLICKHOUSE =
      new ClickHouseContainer("clickhouse/clickhouse-server:26.8");
  private static ClickHouseGateway defaultDatabaseGateway;

  // 같은 이름의 표를 두 데이터베이스에 만들어, 이름만 쓴 표가 어느 쪽으로 가는지 본다.
  @BeforeAll
  static void createNoteTableInBothDatabases() {
    CLICKHOUSE.start();
    defaultDatabaseGateway =
        ClickHouseGateway.connect(
            CLICKHOUSE.getHttpUrl(), CLICKHOUSE.getUsername(), CLICKHOUSE.getPassword());
    defaultDatabaseGateway.execute("CREATE DATABASE " + OTHER_DATABASE);
    defaultDatabaseGateway.execute("CREATE TABLE note " + NOTE_TABLE_COLUMNS);
    defaultDatabaseGateway.execute(
        "CREATE TABLE " + OTHER_DATABASE + ".note " + NOTE_TABLE_COLUMNS);
  }

  @AfterAll
  static void stopClickHouse() {
    defaultDatabaseGateway.close();
    CLICKHOUSE.stop();
  }

  @Test
  void 데이터베이스를_고르면_그_안의_표에_넣고_읽는다() {
    try (ClickHouseGateway otherDatabaseGateway =
        ClickHouseGateway.connect(
            CLICKHOUSE.getHttpUrl(),
            CLICKHOUSE.getUsername(),
            CLICKHOUSE.getPassword(),
            OTHER_DATABASE)) {
      otherDatabaseGateway.insert("note", List.of(Map.of("text", "다른 데이터베이스의 글")));

      assertThat(notesReadBy(otherDatabaseGateway)).containsExactly("다른 데이터베이스의 글");
      assertThat(notesReadBy(defaultDatabaseGateway)).isEmpty();
    }
  }

  private static List<String> notesReadBy(ClickHouseGateway gateway) {
    return gateway.query(FIND_NOTES, Map.of(), record -> record.string("text"));
  }
}
