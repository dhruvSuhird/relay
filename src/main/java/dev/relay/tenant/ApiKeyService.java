package dev.relay.tenant;

import dev.relay.common.error.ConflictException;
import dev.relay.common.error.NotFoundException;
import dev.relay.common.security.TenantAuthenticator;
import dev.relay.common.security.TenantPrincipal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ApiKeyService implements TenantAuthenticator {

  private static final Duration LAST_USED_PRECISION = Duration.ofMinutes(1);

  private final ApiKeyRepository apiKeys;
  private final TenantRepository tenants;
  private final ApiKeyCodec codec;
  private final Clock clock;

  ApiKeyService(
      ApiKeyRepository apiKeys, TenantRepository tenants, ApiKeyCodec codec, Clock clock) {
    this.apiKeys = apiKeys;
    this.tenants = tenants;
    this.codec = codec;
    this.clock = clock;
  }

  @Override
  @Transactional
  public Optional<TenantPrincipal> authenticate(String presentedKey) {
    return codec
        .prefixOf(presentedKey)
        .flatMap(apiKeys::findWithTenant)
        .filter(key -> codec.matches(presentedKey, key.getKeyHash()))
        .filter(key -> !key.isRevoked() && key.getTenant().isActive())
        .map(key -> {
          recordUse(key);
          return new TenantPrincipal(key.getTenant().getId(), key.getId(), key.getRole().name());
        });
  }

  @Transactional
  public CreatedApiKey create(UUID tenantId, String name) {
    Tenant tenant = tenants.findById(tenantId).orElseThrow(() -> new NotFoundException("Tenant"));
    return createFor(tenant, name);
  }

  /** For callers that already have the tenant, such as the one creating it. */
  @Transactional
  public CreatedApiKey createFor(Tenant tenant, String name) {
    GeneratedApiKey generated = codec.generate();
    ApiKey saved =
        apiKeys.save(new ApiKey(tenant, name, Role.TENANT_OWNER, generated, clock.instant()));
    return new CreatedApiKey(saved, generated.plaintext());
  }

  @Transactional(readOnly = true)
  public Page<ApiKey> list(UUID tenantId, Pageable pageable) {
    return apiKeys.findByTenantId(tenantId, pageable);
  }

  @Transactional
  public void revoke(UUID tenantId, UUID keyId) {
    // Without this lock, two requests could each see two active keys and revoke one each.
    tenants.findAndLock(tenantId).orElseThrow(() -> new NotFoundException("Tenant"));
    ApiKey key =
        apiKeys
            .findByIdAndTenantId(keyId, tenantId)
            .orElseThrow(() -> new NotFoundException("API key"));
    if (key.isRevoked()) {
      return;
    }
    if (apiKeys.countByTenantIdAndRevokedAtIsNull(tenantId) == 1) {
      throw new ConflictException("The last active API key can't be revoked; create another first");
    }
    key.revoke(clock.instant());
  }

  private void recordUse(ApiKey key) {
    Instant now = clock.instant();
    Instant staleBefore = now.minus(LAST_USED_PRECISION);
    if (key.getLastUsedAt() == null || key.getLastUsedAt().isBefore(staleBefore)) {
      apiKeys.recordUse(key.getId(), now, staleBefore);
    }
  }
}
