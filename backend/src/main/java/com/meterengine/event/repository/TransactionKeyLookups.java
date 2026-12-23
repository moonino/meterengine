package com.meterengine.event.repository;

import com.meterengine.event.dto.EventTransactionKey;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

// 이미 있는 이벤트를 찾을 키를 한 번에 보낼 수 있는 크기로 나눈다.
// ClickHouse는 HTTP 매개변수 하나를 부호화된 길이로 131,072자까지만 받고, 넘으면 조회를 거절한다.
final class TransactionKeyLookups {

  // 한도보다 여유를 두고 잡는다.
  static final int MAX_PARAMETER_LENGTH = 100_000;
  // UUID 하나가 목록에서 45자다(36자와 아래의 9자). 2,000개면 90,000자다.
  static final int MAX_KEYS_PER_LOOKUP = 2000;
  // 값을 감싸는 따옴표 둘과 쉼표가 부호화되어 세 자씩이 된다.
  private static final int LIST_ITEM_LENGTH = 9;
  private static final int PLAIN_LENGTH = 1;
  private static final int PERCENT_ENCODED_LENGTH = 3;
  // 따옴표와 역슬래시는 앞에 역슬래시가 붙고 둘 다 부호화된다.
  private static final int ESCAPED_LENGTH = 6;

  private TransactionKeyLookups() {}

  static List<List<EventTransactionKey>> split(List<EventTransactionKey> transactionKeys) {
    List<List<EventTransactionKey>> lookups = new ArrayList<>();
    List<EventTransactionKey> lookup = new ArrayList<>();
    int lookupLength = 0;
    for (EventTransactionKey transactionKey : transactionKeys) {
      int keyLength = sentLength(transactionKey.transactionId());
      if (isFull(lookup, lookupLength + keyLength)) {
        lookups.add(lookup);
        lookup = new ArrayList<>();
        lookupLength = 0;
      }
      lookup.add(transactionKey);
      lookupLength += keyLength;
    }
    if (!lookup.isEmpty()) {
      lookups.add(lookup);
    }
    return lookups;
  }

  // transaction_id 하나가 목록 매개변수에서 차지하는 길이다. ClickHouse 26.8에서 잰 경계와 맞춘 셈법이다.
  static int sentLength(String transactionId) {
    int length = LIST_ITEM_LENGTH;
    for (byte character : transactionId.getBytes(StandardCharsets.UTF_8)) {
      length += sentLength(character);
    }
    return length;
  }

  private static int sentLength(byte character) {
    if (character == '\'' || character == '\\') {
      return ESCAPED_LENGTH;
    }
    return isSentAsIs(character) ? PLAIN_LENGTH : PERCENT_ENCODED_LENGTH;
  }

  // 그대로 가는지 확인한 것은 영문, 숫자, 붙임표뿐이다. 나머지는 길게 세어 모자라게 나누는 일이 없게 한다.
  private static boolean isSentAsIs(byte character) {
    return (character >= 'a' && character <= 'z')
        || (character >= 'A' && character <= 'Z')
        || (character >= '0' && character <= '9')
        || character == '-';
  }

  // 키 하나가 한도보다 커도 빈 묶음을 만들지 않고 그 키만 담아 보낸다.
  private static boolean isFull(List<EventTransactionKey> lookup, int lengthWithNextKey) {
    if (lookup.isEmpty()) {
      return false;
    }
    return lookup.size() == MAX_KEYS_PER_LOOKUP || lengthWithNextKey > MAX_PARAMETER_LENGTH;
  }
}
