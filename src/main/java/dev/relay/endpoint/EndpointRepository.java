package dev.relay.endpoint;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** Queries behind the API include the tenant, so another tenant's endpoint looks missing. */
interface EndpointRepository extends JpaRepository<Endpoint, UUID> {

  Page<Endpoint> findByTenantIdAndDeletedAtIsNull(UUID tenantId, Pageable pageable);

  Optional<Endpoint> findByIdAndTenantIdAndDeletedAtIsNull(UUID id, UUID tenantId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
      select e from Endpoint e
      where e.id = :id and e.tenantId = :tenantId and e.deletedAt is null
      """)
  Optional<Endpoint> findAndLock(UUID id, UUID tenantId);

  @Query(
      nativeQuery = true,
      value =
          """
          SELECT wanted.tenant_id AS tenantId, wanted.type AS type, e.id AS endpointId
          FROM unnest(CAST(:tenantIds AS uuid[]), CAST(:types AS text[])) AS wanted (tenant_id, type)
          JOIN endpoints e ON e.tenant_id = wanted.tenant_id AND wanted.type = ANY (e.event_types)
          WHERE e.deleted_at IS NULL AND e.status IN ('ACTIVE', 'FAILING')
          """)
  List<Subscriber> findActiveSubscribers(UUID[] tenantIds, String[] types);

  interface Subscriber {
    UUID getTenantId();

    String getType();

    UUID getEndpointId();
  }

  Optional<Endpoint> findByIdAndStatusInAndDeletedAtIsNull(
      UUID id, Collection<EndpointStatus> statuses);

  /** Does nothing if the status is another one by now, for example because of a pause. */
  @Modifying
  @Query(
      """
      update Endpoint e set e.status = :to, e.updatedAt = :now
      where e.id = :id and e.status = :from
      """)
  void changeStatus(UUID id, EndpointStatus from, EndpointStatus to, Instant now);
}
