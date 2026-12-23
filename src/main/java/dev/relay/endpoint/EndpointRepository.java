package dev.relay.endpoint;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** Queries behind the API include the tenant, so another tenant's endpoint looks missing. */
interface EndpointRepository extends JpaRepository<Endpoint, UUID> {

  Page<Endpoint> findByTenantIdAndDeletedAtIsNull(UUID tenantId, Pageable pageable);

  Optional<Endpoint> findByIdAndTenantIdAndDeletedAtIsNull(UUID id, UUID tenantId);

  @Query(
      nativeQuery = true,
      value =
          """
          SELECT id FROM endpoints
          WHERE tenant_id = :tenantId AND deleted_at IS NULL AND status = 'ACTIVE'
            AND :eventType = ANY (event_types)
          """)
  List<UUID> findActiveSubscribers(UUID tenantId, String eventType);

  Optional<Endpoint> findByIdAndStatusAndDeletedAtIsNull(UUID id, EndpointStatus status);
}
