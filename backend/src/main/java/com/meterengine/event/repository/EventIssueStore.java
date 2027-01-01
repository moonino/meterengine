package com.meterengine.event.repository;

import com.meterengine.event.api.UsagePriceDiagnostics.UnpricedGroup;
import com.meterengine.event.dto.EventIssueResponse;
import com.meterengine.event.dto.EventIssuesResponse.Summary;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

// 청구에 문제가 되는 이벤트를 과금 미터마다 한 행으로 찾는다. 환경은 지금 요청의 환경이다.
public interface EventIssueStore {

  IssuePage search(IssueQuery query, List<UnpricedGroup> unpricedGroups);

  // startAt과 cutoffAt은 month 안이다. customerId, reason, text는 거르지 않으면 null이다.
  record IssueQuery(
      UUID organizationId,
      YearMonth month,
      OffsetDateTime startAt,
      OffsetDateTime cutoffAt,
      UUID customerId,
      String reason,
      String text,
      int page,
      int size) {

    boolean hasText() {
      return text != null && !text.isBlank();
    }

    long skippedRows() {
      return Math.multiplyExact((long) page, size);
    }
  }

  // summary는 페이지가 아니라 조건에 맞는 전체를 센다.
  record IssuePage(List<EventIssueResponse> issues, Summary summary) {}
}
