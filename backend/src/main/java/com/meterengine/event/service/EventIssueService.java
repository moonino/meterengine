package com.meterengine.event.service;

import com.meterengine.customer.api.CustomerDirectory;
import com.meterengine.event.api.UsagePriceDiagnostics;
import com.meterengine.event.dto.EventIssuesResponse;
import com.meterengine.event.dto.UnbilledEventsResponse;
import com.meterengine.event.repository.EventIssueStore;
import com.meterengine.event.repository.EventIssueStore.IssueQuery;
import com.meterengine.global.error.ErrorCode;
import com.meterengine.global.error.NotFoundException;
import com.meterengine.global.time.BillingMonth;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EventIssueService {
  private final EventIssueStore eventIssueStore;
  private final CustomerDirectory customerDirectory;
  private final UsagePriceDiagnostics usagePriceDiagnostics;
  private final UnbilledEventService unbilledEventService;
  private final Clock clock;

  public EventIssueService(
      EventIssueStore eventIssueStore,
      CustomerDirectory customerDirectory,
      UsagePriceDiagnostics usagePriceDiagnostics,
      UnbilledEventService unbilledEventService,
      Clock clock) {
    this.eventIssueStore = eventIssueStore;
    this.customerDirectory = customerDirectory;
    this.usagePriceDiagnostics = usagePriceDiagnostics;
    this.unbilledEventService = unbilledEventService;
    this.clock = clock;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public EventIssuesResponse search(
      UUID organizationId,
      YearMonth requestedMonth,
      UUID customerId,
      String reason,
      String query,
      int page,
      int size) {
    OffsetDateTime now = BillingMonth.now(clock);
    YearMonth month = requestedMonth == null ? YearMonth.from(now) : requestedMonth;
    OffsetDateTime start = BillingMonth.start(month);
    OffsetDateTime cutoff = BillingMonth.cutoff(month, now);
    if (customerId != null && !customerDirectory.exists(organizationId, customerId))
      throw new NotFoundException(ErrorCode.CUSTOMER_NOT_FOUND);
    var result =
        eventIssueStore.search(
            new IssueQuery(
                organizationId, month, start, cutoff, customerId, reason, query, page, size),
            usagePriceDiagnostics.unpriced(organizationId, month, cutoff));
    var warnings = unbilledEventService.aggregate(organizationId, month, cutoff);
    return new EventIssuesResponse(
        month.toString(),
        cutoff,
        page,
        size,
        result.summary().total(),
        result.issues(),
        result.summary(),
        new EventIssuesResponse.Warnings(
            "organization_month",
            warnings.futureTimestamp().eventCount(),
            warnings.negativeQuantity().billableMetrics().stream()
                .mapToLong(UnbilledEventsResponse.MetricCount::eventCount)
                .sum()));
  }
}
