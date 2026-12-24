package com.meterengine.pricing.config;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.meterengine.global.security.OrganizationEnvironments;
import com.meterengine.metric.service.BillableMetricUsageService;
import com.meterengine.metric.service.UsageByStore;
import com.meterengine.organization.entity.Organization;
import com.meterengine.organization.repository.OrganizationRepository;
import com.meterengine.pricing.service.ChargeReconciliation;
import com.meterengine.pricing.service.ChargeService;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ChargeReconciliationConfigTest {

  private static final UUID ORGANIZATION = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  private static final YearMonth MONTH = YearMonth.of(2026, 12);
  private static final OffsetDateTime SETTLED_AT = OffsetDateTime.parse("2026-12-25T04:45+09:00");

  private final BillableMetricUsageService readingPostgres = mock(BillableMetricUsageService.class);
  private final BillableMetricUsageService readingClickHouse =
      mock(BillableMetricUsageService.class);
  private final OrganizationRepository organizationRepository = mock(OrganizationRepository.class);

  @Test
  void 금액_대조는_저장소마다의_사용량_서비스_둘에_묻는다() {
    Organization organization = mock(Organization.class);
    when(organization.getId()).thenReturn(ORGANIZATION);
    when(organizationRepository.findByStatusOrderByCreatedAtAscIdAsc(Organization.ACTIVE))
        .thenReturn(List.of(organization));

    new ApplicationContextRunner()
        .withUserConfiguration(ChargeReconciliationConfig.class)
        .withBean(UsageByStore.class, () -> new UsageByStore(readingPostgres, readingClickHouse))
        .withBean(ChargeService.class, () -> mock(ChargeService.class))
        .withBean(OrganizationRepository.class, () -> organizationRepository)
        .withBean(OrganizationEnvironments.class, () -> mock(OrganizationEnvironments.class))
        .run(
            context -> {
              context.getBean(ChargeReconciliation.class).reconcile(MONTH, SETTLED_AT);

              verify(readingPostgres).aggregate(eq(ORGANIZATION), eq(MONTH), any(), any());
              verify(readingClickHouse).aggregate(eq(ORGANIZATION), eq(MONTH), any(), any());
            });
  }
}
