package com.meterengine.event.repository;

import com.meterengine.event.dto.Event;
import com.meterengine.event.service.EventSearch;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

// 조회마다 전환했는지 다시 물으므로, 단계 값을 바꾸면 배포 없이 읽는 곳이 바뀌고 되돌아간다.
public class ReadCutoverEventReadStore implements EventReadStore {

  private final EventReadStore beforeCutover;
  private final EventReadStore afterCutover;
  private final BooleanSupplier isCutOver;

  public ReadCutoverEventReadStore(
      EventReadStore beforeCutover, EventReadStore afterCutover, BooleanSupplier isCutOver) {
    this.beforeCutover = beforeCutover;
    this.afterCutover = afterCutover;
    this.isCutOver = isCutOver;
  }

  @Override
  public long count(UUID organizationId, UUID customerId, String type, EventSearch search) {
    return answeringStore().count(organizationId, customerId, type, search);
  }

  @Override
  public List<Event> findPage(
      UUID organizationId, UUID customerId, String type, EventSearch search, int page, int size) {
    return answeringStore().findPage(organizationId, customerId, type, search, page, size);
  }

  @Override
  public List<Event> findPageWithoutProperties(
      UUID organizationId, UUID customerId, String type, EventSearch search, int page, int size) {
    return answeringStore()
        .findPageWithoutProperties(organizationId, customerId, type, search, page, size);
  }

  @Override
  public long sumPropertiesBytes(
      UUID organizationId, UUID customerId, String type, EventSearch search) {
    return answeringStore().sumPropertiesBytes(organizationId, customerId, type, search);
  }

  @Override
  public List<String> findTypes(UUID organizationId, UUID customerId, EventSearch search) {
    return answeringStore().findTypes(organizationId, customerId, search);
  }

  @Override
  public List<String> findMonths(UUID organizationId) {
    return answeringStore().findMonths(organizationId);
  }

  @Override
  public Optional<Event> find(UUID organizationId, String transactionId) {
    return answeringStore().find(organizationId, transactionId);
  }

  private EventReadStore answeringStore() {
    return isCutOver.getAsBoolean() ? afterCutover : beforeCutover;
  }
}
