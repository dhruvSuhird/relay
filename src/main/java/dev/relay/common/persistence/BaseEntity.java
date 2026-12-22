package dev.relay.common.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/**
 * An entity that knows its ID before it is saved. {@link Persistable} tells Spring Data which
 * entities are new; without it, a preset ID makes every first save run an extra SELECT.
 */
@MappedSuperclass
public abstract class BaseEntity implements Persistable<UUID> {

  @Id private UUID id;

  @Column(updatable = false)
  private Instant createdAt;

  @Transient private boolean isNew = true;

  protected BaseEntity() {}

  protected BaseEntity(Instant createdAt) {
    this.id = UuidV7.at(createdAt);
    this.createdAt = createdAt;
  }

  @Override
  public UUID getId() {
    return id;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  @Override
  public boolean isNew() {
    return isNew;
  }

  @PostLoad
  @PostPersist
  void markSaved() {
    isNew = false;
  }
}
