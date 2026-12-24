package com.meterengine.pricing.service;

import com.meterengine.global.security.BusinessEnvironment;
import com.meterengine.global.security.BusinessEnvironmentContext;
import com.meterengine.global.security.OrganizationEnvironments;
import com.meterengine.metric.dto.ReconciliationResult;
import com.meterengine.metric.repository.UncomputableUsageException;
import com.meterengine.metric.service.BillableMetricUsageService;
import com.meterengine.metric.service.UsageReconciliation;
import com.meterengine.organization.entity.Organization;
import com.meterengine.organization.repository.OrganizationRepository;
import com.meterengine.pricing.dto.CustomerCharge;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 이중 쓰기 기간에 두 저장소의 사용량으로 낸 청구 예정액이 같은지 도입사의 환경마다 견준다. 기준은 응답에 쓰는 저장소다.
public class ChargeReconciliation {

  private static final long NO_CHARGE = 0L;
  // 사용량이 통째로 갈리면 고객 모두의 금액이 다르다. 어디서 갈렸는지 찾기 시작할 만큼만 로그에 둔다.
  private static final int LOGGED_CUSTOMERS = 10;
  private static final Logger logger = LoggerFactory.getLogger(ChargeReconciliation.class);

  private final BillableMetricUsageService primaryUsage;
  private final BillableMetricUsageService shadowUsage;
  private final ChargeService chargeService;
  private final OrganizationRepository organizationRepository;
  private final OrganizationEnvironments organizationEnvironments;

  public ChargeReconciliation(
      BillableMetricUsageService primaryUsage,
      BillableMetricUsageService shadowUsage,
      ChargeService chargeService,
      OrganizationRepository organizationRepository,
      OrganizationEnvironments organizationEnvironments) {
    this.primaryUsage = primaryUsage;
    this.shadowUsage = shadowUsage;
    this.chargeService = chargeService;
    this.organizationRepository = organizationRepository;
    this.organizationEnvironments = organizationEnvironments;
  }

  // settledAt 전에 받은 이벤트는 두 저장소에 모두 들어가 있다고 보고 그 달의 청구 예정액을 견준다.
  public ReconciliationResult reconcile(YearMonth month, OffsetDateTime settledAt) {
    return organizationRepository.findByStatusOrderByCreatedAtAscIdAsc(Organization.ACTIVE).stream()
        .flatMap(organization -> scopes(organization).stream())
        .map(scope -> BusinessEnvironmentContext.run(scope, () -> compare(scope, month, settledAt)))
        .reduce(ReconciliationResult.NOTHING_COMPARED, ReconciliationResult::plus);
  }

  // 환경 구분 이전 범위와 그 도입사의 환경을 따로 견준다. 고객, 단가, 요금제는 그 범위의 것만 본다.
  private List<BusinessEnvironment> scopes(Organization organization) {
    List<BusinessEnvironment> scopes = new ArrayList<>();
    scopes.add(new BusinessEnvironment(organization.getId(), null, null));
    scopes.addAll(organizationEnvironments.list(organization.getId()));
    return scopes;
  }

  private ReconciliationResult compare(
      BusinessEnvironment scope, YearMonth month, OffsetDateTime settledAt) {
    OffsetDateTime receivedBefore = UsageReconciliation.receivedBefore(month, settledAt);
    List<ChargeDifference> differences;
    try {
      differences =
          differences(
              chargesFrom(primaryUsage, scope, month, settledAt, receivedBefore),
              chargesFrom(shadowUsage, scope, month, settledAt, receivedBefore));
    } catch (UncomputableUsageException uncomputable) {
      logger.info("청구 예정액을 견줄 수 없다. {} {}: {}", scope, month, uncomputable.getMessage());
      return ReconciliationResult.ONE_UNCOMPUTABLE;
    } catch (RuntimeException failure) {
      // 범위 하나의 고장으로 멈추면 나머지에 다른 곳이 있는지 알 수 없다.
      logger.warn("청구 예정액을 견주지 못했다. {} {}", scope, month, failure);
      return ReconciliationResult.ONE_FAILED;
    }
    if (differences.isEmpty()) {
      return ReconciliationResult.ONE_SAME;
    }
    logger.warn(
        "두 저장소의 사용량으로 낸 청구 예정액이 다르다. {} {} 다른 고객 {}곳, 앞의 {}곳: {}",
        scope,
        month,
        differences.size(),
        Math.min(differences.size(), LOGGED_CUSTOMERS),
        differences.stream().limit(LOGGED_CUSTOMERS).toList());
    return ReconciliationResult.ONE_DIFFERENT;
  }

  private Map<UUID, CustomerCharge> chargesFrom(
      BillableMetricUsageService usage,
      BusinessEnvironment scope,
      YearMonth month,
      OffsetDateTime settledAt,
      OffsetDateTime receivedBefore) {
    return chargeService.calculate(
        scope.organizationId(),
        month,
        usage.aggregate(scope.organizationId(), month, settledAt, receivedBefore));
  }

  // 금액이 없는 고객은 한쪽 결과에서 빠질 수 있다. 빠진 쪽은 0원으로 본다.
  private static List<ChargeDifference> differences(
      Map<UUID, CustomerCharge> primaryCharges, Map<UUID, CustomerCharge> shadowCharges) {
    TreeSet<UUID> customerIds = new TreeSet<>(primaryCharges.keySet());
    customerIds.addAll(shadowCharges.keySet());
    return customerIds.stream()
        .map(
            customerId ->
                new ChargeDifference(
                    customerId,
                    amountOf(primaryCharges, customerId),
                    amountOf(shadowCharges, customerId)))
        .filter(amounts -> amounts.primaryAmount() != amounts.shadowAmount())
        .toList();
  }

  private static long amountOf(Map<UUID, CustomerCharge> charges, UUID customerId) {
    CustomerCharge charge = charges.get(customerId);
    return charge == null ? NO_CHARGE : charge.amount();
  }

  private record ChargeDifference(UUID customerId, long primaryAmount, long shadowAmount) {}
}
