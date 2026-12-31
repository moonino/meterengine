package com.meterengine.dashboard.service;

import com.meterengine.dashboard.dto.DashboardInsightsResponse;
import com.meterengine.dashboard.dto.DashboardInsightsResponse.DailyEventCount;
import com.meterengine.dashboard.dto.DashboardInsightsResponse.MonthlyAmount;
import com.meterengine.event.api.EventCalendar;
import com.meterengine.global.security.BusinessEnvironmentContext;
import com.meterengine.global.time.BillingMonth;
import com.meterengine.invoice.entity.Invoice;
import com.meterengine.invoice.repository.InvoiceRepository;
import com.meterengine.invoice.service.DraftInvoiceService;
import com.meterengine.payment.dto.InvoicePaymentResponse;
import com.meterengine.payment.service.InvoicePaymentService;
import com.meterengine.payment.service.PaymentSettingService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardInsightsCalculationService {
  private static final int MONTHLY_AMOUNT_MONTHS = 3;
  private final InvoicePaymentService invoicePaymentService;
  private final PaymentSettingService paymentSettingService;
  private final EventCalendar eventCalendar;
  private final DraftInvoiceService draftInvoiceService;
  private final InvoiceRepository invoiceRepository;
  private final Clock clock;

  DashboardInsightsCalculationService(
      InvoicePaymentService invoicePaymentService,
      PaymentSettingService paymentSettingService,
      EventCalendar eventCalendar,
      DraftInvoiceService draftInvoiceService,
      InvoiceRepository invoiceRepository,
      Clock clock) {
    this.invoicePaymentService = invoicePaymentService;
    this.paymentSettingService = paymentSettingService;
    this.eventCalendar = eventCalendar;
    this.draftInvoiceService = draftInvoiceService;
    this.invoiceRepository = invoiceRepository;
    this.clock = clock;
  }

  /** 지금 업무 환경의 인사이트를 DB에서 계산한다. */
  @Transactional(readOnly = true)
  public DashboardInsightsResponse calculate(UUID organizationId, YearMonth month) {
    String mode =
        BusinessEnvironmentContext.mode() == null
            ? paymentSettingService.get(organizationId).mode()
            : BusinessEnvironmentContext.mode();
    List<MonthlyAmount> monthlyAmounts =
        IntStream.range(0, MONTHLY_AMOUNT_MONTHS)
            .mapToObj(index -> month.minusMonths(MONTHLY_AMOUNT_MONTHS - 1L - index))
            .map(amountMonth -> monthlyAmount(organizationId, amountMonth, mode))
            .toList();
    return new DashboardInsightsResponse(
        month.toString(),
        OffsetDateTime.now(clock),
        monthlyAmounts,
        dailyEventCounts(organizationId, month, BillingMonth.now(clock).toLocalDate()));
  }

  private MonthlyAmount monthlyAmount(UUID organizationId, YearMonth month, String mode) {
    List<InvoicePaymentResponse> payments =
        invoicePaymentService.list(organizationId, month, null, mode).invoicePayments();
    PaymentTotals totals = PaymentTotals.from(payments);
    SupplyAmounts supplyAmounts =
        SupplyAmounts.from(payments, supplyAmountByInvoiceId(organizationId, month));
    return new MonthlyAmount(
        month.toString(),
        totals.finalizedTotalAmount(),
        totals.collectedAmount(),
        supplyAmounts.collected(),
        supplyAmounts.outstanding(),
        draftInvoiceService.preview(organizationId, month).totalAmount());
  }

  private Map<UUID, Long> supplyAmountByInvoiceId(UUID organizationId, YearMonth month) {
    List<Invoice> invoices =
        BusinessEnvironmentContext.environmentId() == null
            ? invoiceRepository.findNewestFirst(organizationId, null, month.toString())
            : invoiceRepository.findNewestFirstScoped(
                organizationId, BusinessEnvironmentContext.environmentId(), null, month.toString());
    return invoices.stream().collect(Collectors.toMap(Invoice::getId, Invoice::getSupplyAmount));
  }

  // 오늘은 아직 끝나지 않아 하루 한 번 계산하는 값에 넣으면 반쪽이 된다. 어제까지만 센다.
  private List<DailyEventCount> dailyEventCounts(
      UUID organizationId, YearMonth month, LocalDate today) {
    LocalDate yesterday = today.minusDays(1);
    LocalDate lastDate =
        yesterday.isBefore(month.atEndOfMonth()) ? yesterday : month.atEndOfMonth();
    return count(organizationId, month.atDay(1), lastDate);
  }

  /** 첫 날부터 마지막 날까지(둘 다 포함, KST) 날짜마다 이벤트 수를 센다. 이벤트가 없는 날은 0이다. */
  @Transactional(readOnly = true)
  public List<DailyEventCount> count(UUID organizationId, LocalDate firstDate, LocalDate lastDate) {
    if (lastDate.isBefore(firstDate)) return List.of();
    Map<LocalDate, Long> eventCountByDate =
        eventCalendar.count(organizationId, startOf(firstDate), startOf(lastDate.plusDays(1)));
    return firstDate
        .datesUntil(lastDate.plusDays(1))
        .map(
            eventDate ->
                new DailyEventCount(eventDate, eventCountByDate.getOrDefault(eventDate, 0L)))
        .toList();
  }

  private static OffsetDateTime startOf(LocalDate eventDate) {
    return eventDate.atStartOfDay(BillingMonth.ZONE).toOffsetDateTime();
  }
}
