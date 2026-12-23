package dev.relay.endpoint;

import dev.relay.common.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Holds the tenant's ID rather than the Tenant, which belongs to another module. */
@Entity
@Table(name = "endpoints")
@DynamicUpdate
class Endpoint extends BaseEntity {

  @Column(updatable = false)
  private UUID tenantId;

  private String url;

  private byte[] secretEnc;
  private byte[] previousSecretEnc;
  private Instant previousSecretExpiresAt;

  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(columnDefinition = "text[]")
  private List<String> eventTypes;

  @Enumerated(EnumType.STRING)
  private EndpointStatus status;

  private Instant updatedAt;
  private Instant deletedAt;

  protected Endpoint() {}

  Endpoint(UUID tenantId, String url, List<String> eventTypes, Instant now) {
    super(now);
    this.tenantId = tenantId;
    this.url = url;
    this.eventTypes = List.copyOf(eventTypes);
    this.status = EndpointStatus.ACTIVE;
    this.updatedAt = now;
  }

  void setEncryptedSecret(byte[] encrypted) {
    this.secretEnc = encrypted;
  }

  /** The secret from before the last one is forgotten. */
  void rotateSecret(byte[] encrypted, Instant now, Instant previousExpiresAt) {
    this.previousSecretEnc = secretEnc;
    this.previousSecretExpiresAt = previousExpiresAt;
    this.secretEnc = encrypted;
    this.updatedAt = now;
  }

  void changeUrl(String newUrl, Instant now) {
    this.url = newUrl;
    this.updatedAt = now;
  }

  void changeEventTypes(List<String> newEventTypes, Instant now) {
    this.eventTypes = List.copyOf(newEventTypes);
    this.updatedAt = now;
  }

  void changeStatus(EndpointStatus newStatus, Instant now) {
    this.status = newStatus;
    this.updatedAt = now;
  }

  void delete(Instant now) {
    this.deletedAt = now;
    this.updatedAt = now;
  }

  /** The newest first. The previous one is included until it expires. */
  List<byte[]> encryptedSecretsAt(Instant now) {
    boolean previousCounts = previousSecretEnc != null && now.isBefore(previousSecretExpiresAt);
    return previousCounts ? List.of(secretEnc, previousSecretEnc) : List.of(secretEnc);
  }

  Instant getPreviousSecretExpiresAt() {
    return previousSecretExpiresAt;
  }

  String getUrl() {
    return url;
  }

  List<String> getEventTypes() {
    return eventTypes;
  }

  EndpointStatus getStatus() {
    return status;
  }

  Instant getUpdatedAt() {
    return updatedAt;
  }
}
