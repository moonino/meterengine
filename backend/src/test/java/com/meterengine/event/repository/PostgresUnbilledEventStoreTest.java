package com.meterengine.event.repository;

import org.springframework.beans.factory.annotation.Autowired;

class PostgresUnbilledEventStoreTest extends UnbilledEventStoreContractTest {

  @Autowired private EventRepository eventRepository;
  @Autowired private UnbilledEventRepository unbilledEventRepository;

  @Override
  protected EventStore eventStore() {
    return eventRepository;
  }

  @Override
  protected UnbilledEventStore unbilledEventStore() {
    return unbilledEventRepository;
  }
}
