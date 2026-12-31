package com.meterengine.event.repository;

import org.springframework.beans.factory.annotation.Autowired;

class PostgresEventReadStoreTest extends EventReadStoreContractTest {

  @Autowired private EventRepository eventRepository;

  @Override
  protected EventStore eventStore() {
    return eventRepository;
  }

  @Override
  protected EventReadStore eventReadStore() {
    return eventRepository;
  }
}
