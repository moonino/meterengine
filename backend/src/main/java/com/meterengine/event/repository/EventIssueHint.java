package com.meterengine.event.repository;

// 문제를 본 사용자가 다음에 할 일이다.
final class EventIssueHint {

  private EventIssueHint() {}

  static String unknownEventType() {
    return "이벤트 유형에 맞는 과금 미터를 등록하거나 전송 유형을 확인하세요.";
  }

  static String invalidTargetProperty() {
    return "과금 미터의 수량 속성과 전송 값의 형식을 확인하세요";
  }

  static String unpricedUsage() {
    return "고객, 과금 미터와 차원에 적용되는 단가를 등록하세요";
  }

  static String unpricedUsageAfterInvoice() {
    return "청구서를 발행한 달이라 단가를 등록해도 이 달 청구에는 반영되지 않습니다";
  }
}
