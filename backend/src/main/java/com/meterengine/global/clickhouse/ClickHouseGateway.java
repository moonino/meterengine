package com.meterengine.global.clickhouse;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.command.CommandResponse;
import com.clickhouse.client.api.insert.InsertResponse;
import com.clickhouse.client.api.query.GenericRecord;
import com.clickhouse.data.ClickHouseFormat;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

// ClickHouse 클라이언트 라이브러리를 부르는 한곳이다. 다른 코드는 이 클래스만 쓴다.
public class ClickHouseGateway implements AutoCloseable {

  private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
  // ClickHouse가 처음부터 두는 데이터베이스의 이름이다.
  private static final String SERVER_DEFAULT_DATABASE = "default";

  private final Client client;

  private ClickHouseGateway(Client client) {
    this.client = client;
  }

  public static ClickHouseGateway connect(String httpUrl, String username, String password) {
    return connect(httpUrl, username, password, SERVER_DEFAULT_DATABASE);
  }

  // 이름만 쓴 표는 고른 데이터베이스에서 찾는다.
  public static ClickHouseGateway connect(
      String httpUrl, String username, String password, String database) {
    return new ClickHouseGateway(
        new Client.Builder()
            .addEndpoint(httpUrl)
            .setUsername(username)
            .setPassword(password)
            .setDefaultDatabase(database)
            // 주소에 붙이면 매개변수를 모두 합쳐 1MiB까지만 보낼 수 있다.
            .useHttpFormDataForQuery(true)
            .build());
  }

  public void execute(String statement) {
    CommandResponse response = await(client.execute(statement), "명령 실행");
    try {
      response.close();
    } catch (Exception closeFailure) {
      throw new DataAccessResourceFailureException("ClickHouse 응답 닫기 실패", closeFailure);
    }
  }

  // 행마다 열 이름과 값을 준다. 한 줄에 JSON 한 개씩(JSONEachRow) 보내 한 번의 요청으로 넣는다.
  public void insert(String table, List<? extends Map<String, ?>> rows) {
    byte[] jsonLines =
        rows.stream()
            .map(JSON_MAPPER::writeValueAsString)
            .collect(Collectors.joining("\n"))
            .getBytes(StandardCharsets.UTF_8);
    try (InsertResponse response =
        await(
            client.insert(table, new ByteArrayInputStream(jsonLines), ClickHouseFormat.JSONEachRow),
            table + "에 넣기")) {
      requireAllWritten(table, rows.size(), response.getWrittenRows());
    }
  }

  // 값은 SQL 글자에 붙이지 않고 {이름:형} 자리에 매개변수로 준다.
  public <T> List<T> query(
      String sql, Map<String, Object> parameters, Function<ClickHouseRecord, T> recordMapper) {
    ClickHouseStatement statement = ClickHouseStatement.of(sql, parameters);
    try {
      return client.queryAll(statement.sql(), statement.valueByParameterName()).stream()
          .map(ClickHouseGateway::record)
          .map(recordMapper)
          .toList();
    } catch (RuntimeException failure) {
      throw new DataAccessResourceFailureException("ClickHouse 조회 실패", failure);
    }
  }

  @Override
  public void close() {
    client.close();
  }

  private static void requireAllWritten(String table, int sentRows, long writtenRows) {
    if (writtenRows != sentRows) {
      throw new DataAccessResourceFailureException(
          "ClickHouse " + table + "에 " + sentRows + "행을 보냈는데 " + writtenRows + "행이 들어갔다");
    }
  }

  private static <T> T await(CompletableFuture<T> response, String work) {
    try {
      return response.get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new DataAccessResourceFailureException("ClickHouse " + work + " 중 중단됨", interrupted);
    } catch (ExecutionException failure) {
      throw new DataAccessResourceFailureException(
          "ClickHouse " + work + " 실패", failure.getCause());
    }
  }

  private static ClickHouseRecord record(GenericRecord genericRecord) {
    return new ClickHouseRecord() {
      @Override
      public UUID uuid(String column) {
        return genericRecord.getUUID(column);
      }

      @Override
      public String string(String column) {
        return genericRecord.getString(column);
      }

      @Override
      public long integer(String column) {
        return genericRecord.getLong(column);
      }

      @Override
      public Instant instant(String column) {
        return genericRecord.getInstant(column);
      }
    };
  }
}
