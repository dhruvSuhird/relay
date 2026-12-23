package dev.relay.tenant;

import dev.relay.common.error.NotFoundException;
import java.time.Clock;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TenantService {

  private static final String FIRST_KEY_NAME = "Default";

  private final TenantRepository tenants;
  private final ApiKeyService apiKeys;
  private final Clock clock;

  TenantService(TenantRepository tenants, ApiKeyService apiKeys, Clock clock) {
    this.tenants = tenants;
    this.apiKeys = apiKeys;
    this.clock = clock;
  }

  /** Saves the tenant and its first key together: a tenant without a key could never sign in. */
  @Transactional
  public CreatedApiKey create(String name) {
    Tenant tenant = tenants.save(new Tenant(name, clock.instant()));
    return apiKeys.createFor(tenant, FIRST_KEY_NAME, Role.TENANT_OWNER);
  }

  @Transactional(readOnly = true)
  public Page<Tenant> list(Pageable pageable) {
    return tenants.findAll(pageable);
  }

  @Transactional(readOnly = true)
  public Tenant get(UUID id) {
    return find(id);
  }

  /** Null means "leave unchanged". */
  @Transactional
  public Tenant update(UUID id, String name, TenantStatus status) {
    Tenant tenant = find(id);
    if (name != null) {
      tenant.rename(name);
    }
    if (status != null) {
      tenant.changeStatus(status);
    }
    return tenant;
  }

  private Tenant find(UUID id) {
    return tenants.findById(id).orElseThrow(() -> new NotFoundException("Tenant"));
  }
}
