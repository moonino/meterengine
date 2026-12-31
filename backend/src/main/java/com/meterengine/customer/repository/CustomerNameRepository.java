package com.meterengine.customer.repository;

import com.meterengine.customer.api.CustomerName;
import com.meterengine.customer.api.CustomerNames;
import com.meterengine.global.security.BusinessEnvironmentContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class CustomerNameRepository implements CustomerNames {

  private final JdbcTemplate jdbcTemplate;

  CustomerNameRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @Override
  public List<CustomerName> findByIds(UUID organizationId, Collection<UUID> customerIds) {
    return jdbcTemplate.query(
        "SELECT id, name FROM customer WHERE organization_id = ? AND environment_scope_id = ? AND id = ANY(?)",
        CustomerNameRepository::customerName,
        organizationId,
        BusinessEnvironmentContext.scopeId(),
        customerIds.toArray(UUID[]::new));
  }

  @Override
  public List<UUID> findIdsContaining(UUID organizationId, String text) {
    return jdbcTemplate.query(
        """
        SELECT id FROM customer
        WHERE organization_id = ? AND environment_scope_id = ?
          AND (position(lower(?) in lower(name)) > 0
            OR position(lower(?) in lower(coalesce(external_id, ''))) > 0)
        """,
        (rs, rowNum) -> rs.getObject("id", UUID.class),
        organizationId,
        BusinessEnvironmentContext.scopeId(),
        text,
        text);
  }

  @Override
  public List<CustomerName> findAllInNameOrder(UUID organizationId) {
    return jdbcTemplate.query(
        "SELECT id, name FROM customer WHERE organization_id = ? AND environment_scope_id = ? ORDER BY name, id",
        CustomerNameRepository::customerName,
        organizationId,
        BusinessEnvironmentContext.scopeId());
  }

  private static CustomerName customerName(ResultSet rs, int rowNum) throws SQLException {
    return new CustomerName(rs.getObject("id", UUID.class), rs.getString("name"));
  }
}
