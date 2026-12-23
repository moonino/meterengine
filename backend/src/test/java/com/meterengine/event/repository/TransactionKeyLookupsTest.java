package com.meterengine.event.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterengine.event.dto.EventTransactionKey;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class TransactionKeyLookupsTest {

  private static final UUID ORGANIZATION_ID = UUID.randomUUID();
  private static final UUID ENVIRONMENT_SCOPE_ID = UUID.randomUUID();
  private static final int LONGEST_TRANSACTION_ID_LENGTH = 255;

  @Test
  void 키가_없으면_찾을_것도_없다() {
    assertThat(TransactionKeyLookups.split(List.of())).isEmpty();
  }

  @Test
  void 한도_안의_키는_한_번에_찾는다() {
    List<EventTransactionKey> keys = keysOf(TransactionKeyLookups.MAX_KEYS_PER_LOOKUP, "tx-");

    assertThat(TransactionKeyLookups.split(keys)).containsExactly(keys);
  }

  @Test
  void 키가_한_번에_찾는_수를_넘으면_나눈다() {
    List<EventTransactionKey> keys = keysOf(TransactionKeyLookups.MAX_KEYS_PER_LOOKUP + 1, "tx-");

    List<List<EventTransactionKey>> lookups = TransactionKeyLookups.split(keys);

    assertThat(lookups)
        .extracting(List::size)
        .containsExactly(TransactionKeyLookups.MAX_KEYS_PER_LOOKUP, 1);
  }

  @Test
  void transaction_id를_보낼_때의_길이_합이_한도를_넘지_않게_나눈다() {
    List<EventTransactionKey> keys = keysOf(200, "가".repeat(LONGEST_TRANSACTION_ID_LENGTH - 3));

    List<List<EventTransactionKey>> lookups = TransactionKeyLookups.split(keys);

    assertThat(lookups)
        .hasSizeGreaterThan(1)
        .allSatisfy(
            lookup ->
                assertThat(sentLength(lookup))
                    .isLessThanOrEqualTo(TransactionKeyLookups.MAX_PARAMETER_LENGTH));
  }

  @Test
  void 영문과_숫자는_한_자로_센다() {
    assertThat(TransactionKeyLookups.sentLength("tx-1"))
        .isEqualTo(TransactionKeyLookups.sentLength("") + 4);
  }

  // 한글 한 글자는 UTF-8로 세 바이트고 바이트마다 %와 두 자리로 간다.
  @Test
  void 한글_한_글자는_아홉_자로_센다() {
    assertThat(TransactionKeyLookups.sentLength("가"))
        .isEqualTo(TransactionKeyLookups.sentLength("") + 9);
  }

  @Test
  void 따옴표와_역슬래시는_여섯_자로_센다() {
    assertThat(TransactionKeyLookups.sentLength("'\\"))
        .isEqualTo(TransactionKeyLookups.sentLength("") + 12);
  }

  @Test
  void 나눠도_키의_차례와_수는_그대로다() {
    List<EventTransactionKey> keys = keysOf(200, "가".repeat(LONGEST_TRANSACTION_ID_LENGTH - 3));

    List<List<EventTransactionKey>> lookups = TransactionKeyLookups.split(keys);

    assertThat(lookups.stream().flatMap(List::stream).toList()).isEqualTo(keys);
  }

  private static List<EventTransactionKey> keysOf(int count, String prefix) {
    return IntStream.range(0, count)
        .mapToObj(
            index -> new EventTransactionKey(ORGANIZATION_ID, ENVIRONMENT_SCOPE_ID, prefix + index))
        .toList();
  }

  private static int sentLength(List<EventTransactionKey> lookup) {
    return lookup.stream()
        .mapToInt(key -> TransactionKeyLookups.sentLength(key.transactionId()))
        .sum();
  }
}
