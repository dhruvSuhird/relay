package dev.relay.tenant;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface ApiKeyRepository extends JpaRepository<ApiKey, UUID> {

  @Query("select k from ApiKey k join fetch k.tenant where k.prefix = :prefix")
  Optional<ApiKey> findWithTenant(String prefix);

  Page<ApiKey> findByTenantId(UUID tenantId, Pageable pageable);

  Optional<ApiKey> findByIdAndTenantId(UUID id, UUID tenantId);

  long countByTenantIdAndRoleAndRevokedAtIsNull(UUID tenantId, Role role);

  /** The condition is repeated here so that simultaneous requests write only once. */
  @Modifying
  @Query(
      """
      update ApiKey k set k.lastUsedAt = :now
      where k.id = :id and (k.lastUsedAt is null or k.lastUsedAt < :staleBefore)
      """)
  void recordUse(UUID id, Instant now, Instant staleBefore);
}
