package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class EventStoreStageTest {

  private static final int UNKNOWN_NUMBER = 9;

  @Test
  void 번호_0은_전환_전이다() {
    assertThat(EventStoreStage.of(0)).isEqualTo(EventStoreStage.BEFORE_TRANSITION);
  }

  @Test
  void 번호_1은_이중_쓰기다() {
    assertThat(EventStoreStage.of(1)).isEqualTo(EventStoreStage.DUAL_WRITE);
  }

  @Test
  void 모르는_번호는_번호를_담아_던진다() {
    assertThatThrownBy(() -> EventStoreStage.of(UNKNOWN_NUMBER))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(String.valueOf(UNKNOWN_NUMBER));
  }

  @Test
  void 전환_전에는_ClickHouse에_쓰지_않는다() {
    assertThat(EventStoreStage.BEFORE_TRANSITION.writesToClickHouse()).isFalse();
  }

  @Test
  void 이중_쓰기에서는_ClickHouse에도_쓴다() {
    assertThat(EventStoreStage.DUAL_WRITE.writesToClickHouse()).isTrue();
  }

  @Test
  void 번호_2는_그림자_조회다() {
    assertThat(EventStoreStage.of(2)).isEqualTo(EventStoreStage.SHADOW_READ);
  }

  @Test
  void 그림자_조회에서도_ClickHouse에_쓴다() {
    assertThat(EventStoreStage.SHADOW_READ.writesToClickHouse()).isTrue();
  }

  @Test
  void 그림자_조회와_읽기_전환_단계에서_그림자_조회를_한다() {
    assertThat(EventStoreStage.BEFORE_TRANSITION.shadowsReads()).isFalse();
    assertThat(EventStoreStage.DUAL_WRITE.shadowsReads()).isFalse();
    assertThat(EventStoreStage.SHADOW_READ.shadowsReads()).isTrue();
    assertThat(EventStoreStage.READ_CUTOVER.shadowsReads()).isTrue();
  }

  @Test
  void 번호_3은_읽기_전환이다() {
    assertThat(EventStoreStage.of(3)).isEqualTo(EventStoreStage.READ_CUTOVER);
  }

  @Test
  void 읽기_전환에서도_ClickHouse에_쓴다() {
    assertThat(EventStoreStage.READ_CUTOVER.writesToClickHouse()).isTrue();
  }

  @Test
  void 읽기_전환부터_ClickHouse에서_읽는다() {
    assertThat(EventStoreStage.BEFORE_TRANSITION.readsFromClickHouse()).isFalse();
    assertThat(EventStoreStage.DUAL_WRITE.readsFromClickHouse()).isFalse();
    assertThat(EventStoreStage.SHADOW_READ.readsFromClickHouse()).isFalse();
    assertThat(EventStoreStage.READ_CUTOVER.readsFromClickHouse()).isTrue();
    assertThat(EventStoreStage.CLICKHOUSE_ONLY.readsFromClickHouse()).isTrue();
  }

  @Test
  void 번호_4는_쓰기_중단이다() {
    assertThat(EventStoreStage.of(4)).isEqualTo(EventStoreStage.CLICKHOUSE_ONLY);
  }

  @Test
  void 쓰기_중단에서만_PostgreSQL에_쓰지_않는다() {
    assertThat(EventStoreStage.values())
        .filteredOn(stage -> !stage.writesToPostgres())
        .containsExactly(EventStoreStage.CLICKHOUSE_ONLY);
  }

  @Test
  void 전환_전과_쓰기_중단에서는_한_저장소에만_쓴다() {
    assertThat(EventStoreStage.values())
        .filteredOn(stage -> !stage.writesToBothStores())
        .containsExactly(EventStoreStage.BEFORE_TRANSITION, EventStoreStage.CLICKHOUSE_ONLY);
  }

  @Test
  void 쓰기_중단에서는_ClickHouse에_쓰고_그림자_조회를_하지_않는다() {
    assertThat(EventStoreStage.CLICKHOUSE_ONLY.writesToClickHouse()).isTrue();
    assertThat(EventStoreStage.CLICKHOUSE_ONLY.shadowsReads()).isFalse();
  }
}
