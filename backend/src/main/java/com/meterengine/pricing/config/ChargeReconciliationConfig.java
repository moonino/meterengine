package com.meterengine.pricing.config;

import com.meterengine.global.security.OrganizationEnvironments;
import com.meterengine.metric.service.UsageByStore;
import com.meterengine.organization.repository.OrganizationRepository;
import com.meterengine.pricing.service.ChargeReconciliation;
import com.meterengine.pricing.service.ChargeService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ChargeReconciliationConfig {

  // 견줄 때는 단계와 무관하게 두 저장소의 사용량으로 각각 계산한다.
  @Bean
  ChargeReconciliation chargeReconciliation(
      UsageByStore usageByStore,
      ChargeService chargeService,
      OrganizationRepository organizationRepository,
      OrganizationEnvironments organizationEnvironments) {
    return new ChargeReconciliation(
        usageByStore.primary(),
        usageByStore.shadow(),
        chargeService,
        organizationRepository,
        organizationEnvironments);
  }
}
