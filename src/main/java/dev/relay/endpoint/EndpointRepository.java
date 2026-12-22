package dev.relay.endpoint;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Every query includes the tenant, so another tenant's endpoint looks like a missing one. */
interface EndpointRepository extends JpaRepository<Endpoint, UUID> {

  Page<Endpoint> findByTenantIdAndDeletedAtIsNull(UUID tenantId, Pageable pageable);

  Optional<Endpoint> findByIdAndTenantIdAndDeletedAtIsNull(UUID id, UUID tenantId);
}
