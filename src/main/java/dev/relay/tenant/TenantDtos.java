package dev.relay.tenant;

import dev.relay.common.web.DisplayName;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;

/** Request and response bodies for tenants and API keys. */
final class TenantDtos {

  private TenantDtos() {}

  record CreateTenantRequest(@NotNull @DisplayName String name) {}

  record UpdateTenantRequest(@DisplayName String name, TenantStatus status) {}

  record TenantResponse(UUID id, String name, TenantStatus status, Instant createdAt) {

    static TenantResponse of(Tenant tenant) {
      return new TenantResponse(
          tenant.getId(), tenant.getName(), tenant.getStatus(), tenant.getCreatedAt());
    }
  }

  record CreatedTenantResponse(TenantResponse tenant, CreatedApiKeyResponse apiKey) {}

  /**
   * @param role an owner key if it is missing
   */
  record CreateApiKeyRequest(@NotNull @DisplayName String name, Role role) {

    CreateApiKeyRequest {
      role = role == null ? Role.TENANT_OWNER : role;
    }
  }

  record ApiKeyResponse(
      UUID id,
      String name,
      String prefix,
      Role role,
      Instant createdAt,
      Instant lastUsedAt,
      Instant revokedAt) {

    static ApiKeyResponse of(ApiKey key) {
      return new ApiKeyResponse(
          key.getId(),
          key.getName(),
          key.getPrefix(),
          key.getRole(),
          key.getCreatedAt(),
          key.getLastUsedAt(),
          key.getRevokedAt());
    }
  }

  /** The only response that contains the key itself. */
  record CreatedApiKeyResponse(
      UUID id, String name, String prefix, Role role, Instant createdAt, String key) {

    static CreatedApiKeyResponse of(CreatedApiKey created) {
      ApiKey key = created.apiKey();
      return new CreatedApiKeyResponse(
          key.getId(),
          key.getName(),
          key.getPrefix(),
          key.getRole(),
          key.getCreatedAt(),
          created.plaintext());
    }

    @Override
    public String toString() {
      return "CreatedApiKeyResponse[prefix=" + prefix + "]";
    }
  }
}
