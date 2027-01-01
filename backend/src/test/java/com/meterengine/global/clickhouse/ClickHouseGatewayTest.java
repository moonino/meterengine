package com.meterengine.global.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 5_000, 50_000})
  void 긴_목록도_매개변수로_보낸다(int size) {
    List<UUID> ids = Stream.generate(UUID::randomUUID).limit(size).toList();

    List<Long> counts =
        defaultDatabaseGateway.query(
            "SELECT length({ids:Array(UUID)}) AS value, countIf(toUUID({id:String}) IN {ids:Array(UUID)}) AS found FROM numbers(1)",
            Map.of("ids", ids, "id", size == 0 ? UUID.randomUUID() : ids.getLast()),
            record -> record.integer("value") + record.integer("found"));

    assertThat(counts).containsExactly(size == 0 ? 0L : size + 1L);
  }

  @Test
  void 긴_글자_목록의_순서와_특수문자를_지킨다() {
    String special = "따옴표'와 \\역슬래시\n줄";
    List<String> texts = new ArrayList<>(Collections.nCopies(3_000, "한글이 든 꽤 긴 글자 묶음입니다"));
    texts.add(special);

    List<String> last =
        defaultDatabaseGateway.query(
            "SELECT {texts:Array(String)}[-1] AS value",
            Map.of("texts", texts),
            record -> record.string("value"));

    assertThat(last).containsExactly(special);
  }
}
