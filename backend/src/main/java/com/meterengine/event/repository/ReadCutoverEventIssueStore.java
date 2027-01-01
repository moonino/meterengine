package com.meterengine.event.repository;

import com.meterengine.event.api.UsagePriceDiagnostics.UnpricedGroup;
import java.util.List;
import java.util.function.BooleanSupplier;

// 조회마다 전환했는지 다시 물으므로, 단계 값을 바꾸면 배포 없이 읽는 곳이 바뀌고 되돌아간다.
public class ReadCutoverEventIssueStore implements EventIssueStore {

  private final EventIssueStore beforeCutover;
  private final EventIssueStore afterCutover;
  private final BooleanSupplier isCutOver;

  public ReadCutoverEventIssueStore(
      EventIssueStore beforeCutover, EventIssueStore afterCutover, BooleanSupplier isCutOver) {
    this.beforeCutover = beforeCutover;
    this.afterCutover = afterCutover;
    this.isCutOver = isCutOver;
  }

  @Override
  public IssuePage search(IssueQuery query, List<UnpricedGroup> unpricedGroups) {
    return (isCutOver.getAsBoolean() ? afterCutover : beforeCutover).search(query, unpricedGroups);
  }
}
