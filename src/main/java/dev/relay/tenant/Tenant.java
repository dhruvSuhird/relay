package dev.relay.tenant;

import dev.relay.common.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@Table(name = "tenants")
@DynamicUpdate
class Tenant extends BaseEntity {

  private String name;

  @Enumerated(EnumType.STRING)
  private TenantStatus status;

  protected Tenant() {}

  Tenant(String name, Instant now) {
    super(now);
    this.name = name;
    this.status = TenantStatus.ACTIVE;
  }

  void rename(String newName) {
    this.name = newName;
  }

  void changeStatus(TenantStatus newStatus) {
    this.status = newStatus;
  }

  boolean isActive() {
    return status == TenantStatus.ACTIVE;
  }

  String getName() {
    return name;
  }

  TenantStatus getStatus() {
    return status;
  }
}
