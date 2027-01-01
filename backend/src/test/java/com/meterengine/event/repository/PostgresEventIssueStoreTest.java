package com.meterengine.event.repository;

import org.springframework.beans.factory.annotation.Autowired;

class PostgresEventIssueStoreTest extends EventIssueStoreContractTest {

  @Autowired private EventRepository eventRepository;
  @Autowired private EventIssueRepository eventIssueRepository;

  @Override
  protected EventStore eventStore() {
    return eventRepository;
  }

  @Override
  protected EventIssueStore eventIssueStore() {
    return eventIssueRepository;
  }
}
