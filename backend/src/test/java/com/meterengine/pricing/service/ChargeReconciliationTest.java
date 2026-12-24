package com.meterengine.pricing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.meterengine.global.security.BusinessEnvironment;
import com.meterengine.global.security.BusinessEnvironmentContext;
import com.meterengine.global.security.OrganizationEnvironments;
import com.meterengine.metric.dto.BillableMetricUsage;
import com.meterengine.metric.dto.ReconciliationResult;
import com.meterengine.metric.repository.UncomputableUsageException;
import com.meterengine.metric.service.BillableMetricUsageService;
import com.meterengine.organization.entity.Organization;
import com.meterengine.organization.repository.OrganizationRepository;
import com.meterengine.pricing.dto.CustomerCharge;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChargeReconciliationTest {

  private static final UUID ORGANIZATION = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  private static final UUID ENVIRONMENT = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
  private static final UUID CUSTOMER = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final BusinessEnvironment BEFORE_ENVIRONMENTS =
      new BusinessEnvironment(ORGANIZATION, null, null);
  private static final BusinessEnvironment TEST_ENVIRONMENT =
      new BusinessEnvironment(ORGANIZATION, ENVIRONMENT, "test");
  private static final YearMonth DECEMBER = YearMonth.of(2026, 12);
  private static final OffsetDateTime DURING_DECEMBER =
      OffsetDateTime.parse("2026-12-25T04:45+09:00");
  // 12월 사용량의 집계 마감 시각은 1월 2일 00:00 KST다.
  private static final OffsetDateTime AFTER_DECEMBER_CUTOFF =
      OffsetDateTime.parse("2027-01-05T04:45+09:00");
  private static final OffsetDateTime DECEMBER_CUTOFF =
      OffsetDateTime.parse("2027-01-02T00:00+09:00");
  private static final List<BillableMetricUsage> PRIMARY_USAGES =
      List.of(new BillableMetricUsage(null, List.of()));
  private static final List<BillableMetricUsage> SHADOW_USAGES =
      List.of(new BillableMetricUsage(null, List.of()), new BillableMetricUsage(null, List.of()));
  private static final ReconciliationResult ONE_SAME_PER_SCOPE =
      new ReconciliationResult(2, 0, 0, 0);

  private final BillableMetricUsageService primaryUsage = mock(BillableMetricUsageService.class);
  private final BillableMetricUsageService shadowUsage = mock(BillableMetricUsageService.class);
  private final ChargeService chargeService = mock(ChargeService.class);
  private final OrganizationRepository organizationRepository = mock(OrganizationRepository.class);
  private final OrganizationEnvironments organizationEnvironments =
      mock(OrganizationEnvironments.class);
  private final ChargeReconciliation chargeReconciliation =
      new ChargeReconciliation(
          primaryUsage,
          shadowUsage,
          chargeService,
          organizationRepository,
          organizationEnvironments);

  @BeforeEach
  void oneOrganizationWithOneEnvironment() {
    Organization organization = mock(Organization.class);
    when(organization.getId()).thenReturn(ORGANIZATION);
    when(organizationRepository.findByStatusOrderByCreatedAtAscIdAsc(Organization.ACTIVE))
        .thenReturn(List.of(organization));
    when(organizationEnvironments.list(ORGANIZATION)).thenReturn(List.of(TEST_ENVIRONMENT));
    when(primaryUsage.aggregate(eq(ORGANIZATION), any(), any(), any())).thenReturn(PRIMARY_USAGES);
    when(shadowUsage.aggregate(eq(ORGANIZATION), any(), any(), any())).thenReturn(SHADOW_USAGES);
  }

  // 환경 구분 이전 범위와 도입사의 환경을 따로 견준다. 고객과 단가는 그 범위의 것만 본다.
  @Test
  void 두_저장소의_사용량으로_낸_금액이_같은_범위는_같음으로_센다() {
    charges(PRIMARY_USAGES, Map.of(CUSTOMER, chargeOf(1200)));
    charges(SHADOW_USAGES, Map.of(CUSTOMER, chargeOf(1200)));

    assertThat(reconcileDuringDecember()).isEqualTo(ONE_SAME_PER_SCOPE);
  }

  @Test
  void 금액이_다른_고객이_있는_범위는_다름으로_센다() {
    charges(PRIMARY_USAGES, Map.of(CUSTOMER, chargeOf(1200)));
    charges(SHADOW_USAGES, Map.of(CUSTOMER, chargeOf(1201)));

    assertThat(reconcileDuringDecember()).isEqualTo(new ReconciliationResult(0, 2, 0, 0));
  }

  @Test
  void 한쪽에만_있는_고객의_금액은_다른_쪽에서_0으로_본다() {
    charges(PRIMARY_USAGES, Map.of(CUSTOMER, chargeOf(0)));
    charges(SHADOW_USAGES, Map.of());

    assertThat(reconcileDuringDecember()).isEqualTo(ONE_SAME_PER_SCOPE);
  }

  @Test
  void 견주는_쪽에만_금액이_있는_고객은_다르다() {
    charges(PRIMARY_USAGES, Map.of());
    charges(SHADOW_USAGES, Map.of(CUSTOMER, chargeOf(300)));

    assertThat(reconcileDuringDecember()).isEqualTo(new ReconciliationResult(0, 2, 0, 0));
  }

  @Test
  void 기준_쪽에만_금액이_있는_고객은_다르다() {
    charges(PRIMARY_USAGES, Map.of(CUSTOMER, chargeOf(300)));
    charges(SHADOW_USAGES, Map.of());

    assertThat(reconcileDuringDecember()).isEqualTo(new ReconciliationResult(0, 2, 0, 0));
  }

  // 견주는 저장소가 틀린 값을 내는 대신 계산을 거절한 것은 고장과 따로 센다.
  @Test
  void 사용량_계산을_거절한_범위는_견줄_수_없음으로_센다() {
    when(shadowUsage.aggregate(eq(ORGANIZATION), any(), any(), any()))
        .thenThrow(new UncomputableUsageException("범위를 넘는 숫자"));

    assertThat(reconcileDuringDecember()).isEqualTo(new ReconciliationResult(0, 0, 2, 0));
  }

  @Test
  void 계산이_실패한_범위는_실패로_세고_나머지를_견준다() {
    when(chargeService.calculate(ORGANIZATION, DECEMBER, PRIMARY_USAGES))
        .thenThrow(new IllegalStateException("단가를 읽지 못했다"))
        .thenReturn(Map.of());
    charges(SHADOW_USAGES, Map.of());

    assertThat(reconcileDuringDecember()).isEqualTo(new ReconciliationResult(1, 0, 0, 1));
  }

  // 금액 계산은 지금 환경의 단가와 요금제를 읽는다.
  @Test
  void 범위마다_그_환경에서_계산한다() {
    List<UUID> environmentsDuringCalculation = new ArrayList<>();
    when(chargeService.calculate(any(), any(), eq(SHADOW_USAGES)))
        .thenAnswer(
            invocation -> {
              environmentsDuringCalculation.add(BusinessEnvironmentContext.environmentId());
              return Map.of();
            });

    reconcileDuringDecember();

    assertThat(environmentsDuringCalculation).containsExactly(null, ENVIRONMENT);
  }

  @Test
  void 그_달의_견주는_시각까지를_두_저장소에_같이_묻는다() {
    reconcileDuringDecember();

    verify(primaryUsage, times(2))
        .aggregate(ORGANIZATION, DECEMBER, DURING_DECEMBER, DURING_DECEMBER);
    verify(shadowUsage, times(2))
        .aggregate(ORGANIZATION, DECEMBER, DURING_DECEMBER, DURING_DECEMBER);
  }

  // 마감 뒤에 받은 이벤트는 청구에 들어가지 않는다. 청구가 쓰는 것과 같은 사용량으로 금액을 낸다.
  @Test
  void 집계_마감_시각이_지난_달은_마감_시각_전에_받은_이벤트로_계산한다() {
    chargeReconciliation.reconcile(DECEMBER, AFTER_DECEMBER_CUTOFF);

    verify(shadowUsage, times(2))
        .aggregate(ORGANIZATION, DECEMBER, AFTER_DECEMBER_CUTOFF, DECEMBER_CUTOFF);
  }

  private ReconciliationResult reconcileDuringDecember() {
    return chargeReconciliation.reconcile(DECEMBER, DURING_DECEMBER);
  }

  private void charges(List<BillableMetricUsage> usages, Map<UUID, CustomerCharge> charges) {
    when(chargeService.calculate(ORGANIZATION, DECEMBER, usages)).thenReturn(charges);
  }

  private static CustomerCharge chargeOf(long amount) {
    return new CustomerCharge(CUSTOMER, amount, List.of(), List.of(), List.of());
  }
}
