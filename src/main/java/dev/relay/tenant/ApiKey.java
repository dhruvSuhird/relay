package dev.relay.tenant;

import dev.relay.common.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@Table(name = "api_keys")
@DynamicUpdate
class ApiKey extends BaseEntity {

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "tenant_id", updatable = false)
  private Tenant tenant;

  private String name;
  private String prefix;
  private String keyHash;

  @Enumerated(EnumType.STRING)
  private Role role;

  private Instant lastUsedAt;
  private Instant revokedAt;

  protected ApiKey() {}

  ApiKey(Tenant tenant, String name, Role role, GeneratedApiKey key, Instant now) {
    super(now);
    this.tenant = tenant;
    this.name = name;
    this.role = role;
    this.prefix = key.prefix();
    this.keyHash = key.hash();
  }

  void revoke(Instant now) {
    this.revokedAt = now;
  }

  boolean isRevoked() {
    return revokedAt != null;
  }

  Tenant getTenant() {
    return tenant;
  }

  String getName() {
    return name;
  }

  String getPrefix() {
    return prefix;
  }

  String getKeyHash() {
    return keyHash;
  }

  Role getRole() {
    return role;
  }

  Instant getLastUsedAt() {
    return lastUsedAt;
  }

  Instant getRevokedAt() {
    return revokedAt;
  }
}
