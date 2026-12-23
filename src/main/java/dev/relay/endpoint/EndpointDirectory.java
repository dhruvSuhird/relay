package dev.relay.endpoint;

import dev.relay.common.crypto.SecretCipher;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What other modules may ask about endpoints. Paused and deleted ones are never returned. */
@Service
public class EndpointDirectory {

  private final EndpointRepository endpoints;
  private final SecretCipher cipher;

  EndpointDirectory(EndpointRepository endpoints, SecretCipher cipher) {
    this.endpoints = endpoints;
    this.cipher = cipher;
  }

  @Transactional(readOnly = true)
  public List<UUID> findSubscribers(UUID tenantId, String eventType) {
    return endpoints.findActiveSubscribers(tenantId, eventType);
  }

  @Transactional(readOnly = true)
  public boolean isActive(UUID endpointId) {
    return endpoints
        .findByIdAndStatusAndDeletedAtIsNull(endpointId, EndpointStatus.ACTIVE)
        .isPresent();
  }

  @Transactional(readOnly = true)
  public Optional<DeliveryTarget> findTarget(UUID endpointId) {
    return endpoints
        .findByIdAndStatusAndDeletedAtIsNull(endpointId, EndpointStatus.ACTIVE)
        .map(e -> new DeliveryTarget(e.getUrl(), cipher.decrypt(e.getSecretEnc(), e.getId())));
  }
}
