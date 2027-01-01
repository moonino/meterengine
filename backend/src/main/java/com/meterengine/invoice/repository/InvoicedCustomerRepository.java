package com.meterengine.invoice.repository;

import com.meterengine.event.api.InvoicedCustomers;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.time.YearMonth;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class InvoicedCustomerRepository implements InvoicedCustomers {

  private final JdbcTemplate jdbcTemplate;

  InvoicedCustomerRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @Override
  public Set<UUID> findInvoiced(
      UUID organizationId, YearMonth month, Collection<UUID> customerIds) {
    return Set.copyOf(
        jdbcTemplate.query(
            """
            SELECT DISTINCT customer_id FROM invoice
            WHERE organization_id = ? AND environment_scope_id = ? AND period = ?
              AND customer_id = ANY(?)
            """,
            (rs, rowNum) -> rs.getObject("customer_id", UUID.class),
            organizationId,
            BusinessEnvironmentContext.scopeId(),
            month.toString(),
            customerIds.toArray(UUID[]::new)));
  }
}
