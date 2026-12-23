package dev.relay.endpoint;

import dev.relay.common.crypto.SecretCipher;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What other modules may ask about endpoints. Paused and deleted ones are never returned. */
@Service
public class EndpointDirectory {

  private static final Set<EndpointStatus> RECEIVING =
      EnumSet.of(EndpointStatus.ACTIVE, EndpointStatus.FAILING);

  private final EndpointRepository endpoints;
  private final SecretCipher cipher;
  private final Clock clock;

  EndpointDirectory(EndpointRepository endpoints, SecretCipher cipher, Clock clock) {
    this.endpoints = endpoints;
    this.cipher = cipher;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public List<UUID> findSubscribers(UUID tenantId, String eventType) {
    return endpoints.findActiveSubscribers(tenantId, eventType);
  }

  @Transactional(readOnly = true)
  public boolean isActive(UUID endpointId) {
    return endpoints.findByIdAndStatusInAndDeletedAtIsNull(endpointId, RECEIVING).isPresent();
  }

  @Transactional(readOnly = true)
  public Optional<DeliveryTarget> findTarget(UUID endpointId) {
    return endpoints
        .findByIdAndStatusInAndDeletedAtIsNull(endpointId, RECEIVING)
        .map(e ->
            new DeliveryTarget(
                e.getUrl(),
                e.encryptedSecretsAt(clock.instant()).stream()
                    .map(secret -> cipher.decrypt(secret, e.getId()))
                    .toList(),
                e.getStatus() == EndpointStatus.FAILING));
  }

  /** Shows the tenant that its endpoint needs attention. It still receives events. */
  @Transactional
  public void markFailing(UUID endpointId) {
    endpoints.changeStatus(
        endpointId, EndpointStatus.ACTIVE, EndpointStatus.FAILING, clock.instant());
  }

  @Transactional
  public void markRecovered(UUID endpointId) {
    endpoints.changeStatus(
        endpointId, EndpointStatus.FAILING, EndpointStatus.ACTIVE, clock.instant());
  }
}
