package com.meterengine.metric.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterengine.customer.entity.Customer;
import com.meterengine.customer.repository.CustomerRepository;
import com.meterengine.metric.dto.AggregatedQuantities;
import com.meterengine.metric.dto.BillableMetricUsage;
import com.meterengine.metric.dto.CustomerUsage;
import com.meterengine.metric.dto.DimensionUsage;
import com.meterengine.metric.entity.BillableMetric;
import com.meterengine.metric.repository.BillableMetricRepository;
import com.meterengine.metric.repository.MetricUsageStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BillableMetricUsageServiceTest {

  private static final UUID ORGANIZATION_ID = UUID.randomUUID();
  private static final YearMonth AUGUST = YearMonth.of(2026, 8);
  private static final Clock OCTOBER_26 =
      Clock.fixed(Instant.parse("2026-10-26T01:00:00Z"), ZoneOffset.UTC);

  @Mock private MetricUsageStore metricUsageStore;
  @Mock private BillableMetricRepository billableMetricRepository;
  @Mock private CustomerRepository customerRepository;
  @Mock private com.meterengine.metric.repository.BillableMetricPeriodRepository periodRepository;

  @Captor private ArgumentCaptor<OffsetDateTime> startCaptor;
  @Captor private ArgumentCaptor<OffsetDateTime> endCaptor;
  @Captor private ArgumentCaptor<OffsetDateTime> receivedBeforeCaptor;

  private BillableMetricUsageService billableMetricUsageService;

  @BeforeEach
  void setUp() {
    billableMetricUsageService =
        new BillableMetricUsageService(
            metricUsageStore,
            billableMetricRepository,
            customerRepository,
            periodRepository,
            OCTOBER_26);
  }

  @Test
  void 기본_달은_주입한_시계의_KST_달이다() {
    Clock lastMomentOfAugust = Clock.fixed(Instant.parse("2026-08-31T14:59:59Z"), ZoneOffset.UTC);
    Clock firstMomentOfSeptember =
        Clock.fixed(Instant.parse("2026-08-31T15:00:00Z"), ZoneOffset.UTC);

    assertThat(BillableMetricUsageService.currentMonth(lastMomentOfAugust)).isEqualTo(AUGUST);
    assertThat(BillableMetricUsageService.currentMonth(firstMomentOfSeptember))
        .isEqualTo(YearMonth.of(2026, 9));
  }

  @Test
  void 집계_마감_시각은_다음_달_2일_0시_KST다() {
    assertThat(BillableMetricUsageService.cutoffAt(AUGUST))
        .isEqualTo(OffsetDateTime.parse("2026-09-02T00:00:00+09:00"));
    assertThat(BillableMetricUsageService.cutoffAt(YearMonth.of(2026, 12)))
        .isEqualTo(OffsetDateTime.parse("2027-01-02T00:00:00+09:00"));
    assertThat(BillableMetricUsageService.cutoffAt(YearMonth.of(2027, 1)))
        .isEqualTo(OffsetDateTime.parse("2027-02-02T00:00:00+09:00"));
  }

  @Test
  void 이번_달을_집계하면_끝은_주입한_시계의_지금이고_받은_시각_상한은_그_달_마감이다() {
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(List.of(billableMetric("token-usage", "token")));
    when(customerRepository.findByOrganizationIdOrderByNameAscIdAsc(ORGANIZATION_ID))
        .thenReturn(List.of());
    when(metricUsageStore.aggregate(any(BillableMetric.class), any(), any(), any(), any()))
        .thenReturn(quantities(Map.of(), Map.of()));

    billableMetricUsageService.aggregate(ORGANIZATION_ID, YearMonth.of(2026, 10));

    verify(metricUsageStore)
        .aggregate(
            any(BillableMetric.class),
            startCaptor.capture(),
            endCaptor.capture(),
            receivedBeforeCaptor.capture(),
            any());
    assertThat(endCaptor.getValue()).isEqualTo(OffsetDateTime.parse("2026-10-26T10:00:00+09:00"));
    assertThat(receivedBeforeCaptor.getValue())
        .isEqualTo(OffsetDateTime.parse("2026-11-02T00:00:00+09:00"));
  }

  @Test
  void 기간은_KST_월의_반열린_구간으로_넘긴다() {
    UUID customerId = UUID.randomUUID();
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(List.of(billableMetric("token-usage", "token")));
    when(customerRepository.findByOrganizationIdOrderByNameAscIdAsc(ORGANIZATION_ID))
        .thenReturn(List.of(new Customer(customerId, ORGANIZATION_ID, "아크메", null)));
    when(metricUsageStore.aggregate(any(BillableMetric.class), any(), any(), any(), any()))
        .thenReturn(quantities(Map.of(), Map.of()));

    billableMetricUsageService.aggregate(ORGANIZATION_ID, AUGUST);

    verify(metricUsageStore)
        .aggregate(
            argThat(metric -> "token".equals(metric.getTargetProperty())),
            startCaptor.capture(),
            endCaptor.capture(),
            receivedBeforeCaptor.capture(),
            any());
    assertThat(startCaptor.getValue()).isEqualTo(OffsetDateTime.parse("2026-08-01T00:00:00+09:00"));
    assertThat(endCaptor.getValue()).isEqualTo(OffsetDateTime.parse("2026-09-01T00:00:00+09:00"));
    assertThat(receivedBeforeCaptor.getValue())
        .isEqualTo(OffsetDateTime.parse("2026-09-02T00:00:00+09:00"));
  }

  @Test
  void 지난_달의_집계_끝은_다음_달_1일_자정이다() {
    OffsetDateTime now = OffsetDateTime.parse("2026-10-26T10:00:00+09:00");

    assertThat(BillableMetricUsageService.aggregationEnd(AUGUST, now))
        .isEqualTo(OffsetDateTime.parse("2026-09-01T00:00:00+09:00"));
  }

  @Test
  void 지금이_다음_달_1일_자정이면_집계_끝은_그_자정이다() {
    OffsetDateTime now = OffsetDateTime.parse("2026-09-01T00:00:00+09:00");

    assertThat(BillableMetricUsageService.aggregationEnd(AUGUST, now)).isEqualTo(now);
  }

  @Test
  void 이번_달의_집계_끝은_지금이다() {
    OffsetDateTime now = OffsetDateTime.parse("2026-10-26T10:00:00+09:00");

    assertThat(BillableMetricUsageService.aggregationEnd(YearMonth.of(2026, 10), now))
        .isEqualTo(now);
  }

  @Test
  void 다음_달의_집계_끝은_지금이라_그_달_시작보다_이르다() {
    OffsetDateTime now = OffsetDateTime.parse("2026-10-26T10:00:00+09:00");

    OffsetDateTime end = BillableMetricUsageService.aggregationEnd(YearMonth.of(2026, 11), now);

    assertThat(end).isEqualTo(now);
    assertThat(end).isBefore(OffsetDateTime.parse("2026-11-01T00:00:00+09:00"));
  }

  @Test
  void 이벤트가_없는_고객도_0으로_결과에_들어간다() {
    UUID withEvents = UUID.randomUUID();
    UUID withoutEvents = UUID.randomUUID();
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(List.of(billableMetric("token-usage", "token")));
    when(customerRepository.findByOrganizationIdOrderByNameAscIdAsc(ORGANIZATION_ID))
        .thenReturn(
            List.of(
                new Customer(withEvents, ORGANIZATION_ID, "아크메", null),
                new Customer(withoutEvents, ORGANIZATION_ID, "베타", null)));
    when(metricUsageStore.aggregate(any(BillableMetric.class), any(), any(), any(), any()))
        .thenReturn(
            quantities(
                Map.of(withEvents, baseDimensionUsage("1200")),
                Map.of(withEvents, List.of(baseDimensionUsage("1200")))));

    List<CustomerUsage> customerUsages =
        billableMetricUsageService.aggregate(ORGANIZATION_ID, AUGUST).getFirst().customers();

    assertThat(customerUsages)
        .containsExactly(
            new CustomerUsage(
                withEvents, "아크메", new BigDecimal("1200"), List.of(baseDimensionUsage("1200"))),
            new CustomerUsage(withoutEvents, "베타", BigDecimal.ZERO, List.of()));
  }

  @Test
  void 고객의_수량은_집계_결과의_고객_합계다() {
    UUID customerId = UUID.randomUUID();
    DimensionUsage opus = new DimensionUsage(Map.of("model", "opus-5"), new BigDecimal("500"));
    DimensionUsage haiku = new DimensionUsage(Map.of("model", "haiku-5"), new BigDecimal("300"));
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(List.of(billableMetric("token-usage", "token")));
    when(customerRepository.findByOrganizationIdOrderByNameAscIdAsc(ORGANIZATION_ID))
        .thenReturn(List.of(new Customer(customerId, ORGANIZATION_ID, "아크메", null)));
    when(metricUsageStore.aggregate(any(BillableMetric.class), any(), any(), any(), any()))
        .thenReturn(
            quantities(
                Map.of(customerId, baseDimensionUsage("800")),
                Map.of(customerId, List.of(opus, haiku))));

    CustomerUsage customerUsage =
        billableMetricUsageService
            .aggregate(ORGANIZATION_ID, AUGUST)
            .getFirst()
            .customers()
            .getFirst();

    assertThat(customerUsage.quantity()).isEqualByComparingTo("800");
    assertThat(customerUsage.dimensionUsages()).containsExactly(opus, haiku);
  }

  @Test
  void 미터가_여러_개면_미터마다_집계해_묶는다() {
    UUID customerId = UUID.randomUUID();
    BillableMetric tokens = billableMetric("token-usage", "token");
    BillableMetric requests = billableMetric("request-usage", "request");
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(List.of(tokens, requests));
    when(customerRepository.findByOrganizationIdOrderByNameAscIdAsc(ORGANIZATION_ID))
        .thenReturn(List.of(new Customer(customerId, ORGANIZATION_ID, "아크메", null)));
    when(metricUsageStore.aggregate(eq(tokens), any(), any(), any(), any()))
        .thenReturn(
            quantities(
                Map.of(customerId, baseDimensionUsage("1200")),
                Map.of(customerId, List.of(baseDimensionUsage("1200")))));
    when(metricUsageStore.aggregate(eq(requests), any(), any(), any(), any()))
        .thenReturn(
            quantities(
                Map.of(customerId, baseDimensionUsage("7")),
                Map.of(customerId, List.of(baseDimensionUsage("7")))));

    List<BillableMetricUsage> billableMetricUsages =
        billableMetricUsageService.aggregate(ORGANIZATION_ID, AUGUST);

    assertThat(billableMetricUsages)
        .extracting(usage -> usage.billableMetric().getCode())
        .containsExactly(tokens.getCode(), requests.getCode());
    assertThat(billableMetricUsages.get(0).customers().getFirst().quantity())
        .isEqualByComparingTo("1200");
    assertThat(billableMetricUsages.get(1).customers().getFirst().quantity())
        .isEqualByComparingTo("7");
  }

  @Test
  void 미터가_없으면_고객을_조회하지도_않고_빈_결과다() {
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(List.of());

    assertThat(billableMetricUsageService.aggregate(ORGANIZATION_ID, AUGUST)).isEmpty();

    verifyNoInteractions(customerRepository, metricUsageStore);
  }

  @Test
  void 아직_구현하지_않은_집계_방식이면_조용히_0을_내지_않고_멈춘다() {
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(
            List.of(
                new BillableMetric(
                    ORGANIZATION_ID,
                    "api-calls",
                    "API 호출 수",
                    "chat_completion",
                    "COUNT",
                    null,
                    List.of())));
    when(customerRepository.findByOrganizationIdOrderByNameAscIdAsc(ORGANIZATION_ID))
        .thenReturn(List.of(new Customer(UUID.randomUUID(), ORGANIZATION_ID, "아크메", null)));

    assertThatThrownBy(() -> billableMetricUsageService.aggregate(ORGANIZATION_ID, AUGUST))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("api-calls")
        .hasMessageContaining("COUNT");

    verify(metricUsageStore, never()).aggregate(any(), any(), any(), any(), any());
  }

  @Test
  void SUM인데_합할_대상_키가_없는_미터도_멈춘다() {
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(
            List.of(
                new BillableMetric(
                    ORGANIZATION_ID,
                    "broken",
                    "잘못 등록된 과금 미터",
                    "chat_completion",
                    "sum",
                    null,
                    List.of())));
    when(customerRepository.findByOrganizationIdOrderByNameAscIdAsc(ORGANIZATION_ID))
        .thenReturn(List.of(new Customer(UUID.randomUUID(), ORGANIZATION_ID, "아크메", null)));

    assertThatThrownBy(() -> billableMetricUsageService.aggregate(ORGANIZATION_ID, AUGUST))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("target_property");

    verify(metricUsageStore, never()).aggregate(any(), any(), any(), any(), any());
  }

  @Test
  void 다른_저장소를_읽는_서비스는_그_저장소에_묻는다() {
    MetricUsageStore otherStore = mock(MetricUsageStore.class);
    when(billableMetricRepository.findByOrganizationIdOrderByCodeAsc(ORGANIZATION_ID))
        .thenReturn(List.of(billableMetric("token-usage", "token")));
    when(customerRepository.findByOrganizationIdOrderByNameAscIdAsc(ORGANIZATION_ID))
        .thenReturn(List.of());
    when(otherStore.aggregate(any(BillableMetric.class), any(), any(), any(), any()))
        .thenReturn(quantities(Map.of(), Map.of()));

    billableMetricUsageService.reading(otherStore).aggregate(ORGANIZATION_ID, AUGUST);

    verify(otherStore).aggregate(any(BillableMetric.class), any(), any(), any(), any());
    verifyNoInteractions(metricUsageStore);
  }

  private static AggregatedQuantities quantities(
      Map<UUID, DimensionUsage> totalByCustomerId,
      Map<UUID, List<DimensionUsage>> dimensionUsagesByCustomerId) {
    return new AggregatedQuantities(totalByCustomerId, dimensionUsagesByCustomerId);
  }

  private static DimensionUsage baseDimensionUsage(String quantity) {
    return new DimensionUsage(Map.of(), new BigDecimal(quantity));
  }

  private BillableMetric billableMetric(String code, String targetProperty) {
    return new BillableMetric(
        ORGANIZATION_ID,
        code,
        code + " 과금 미터",
        "chat_completion",
        "sum",
        targetProperty,
        List.of());
  }
}
