package dev.relay.endpoint;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;

import dev.relay.common.crypto.SecretCipher;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What other modules may ask about endpoints. */
@Service
public class EndpointDirectory {

  /** What decides who gets an event. */
  public record EventType(UUID tenantId, String type) {}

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

  /** Those without any subscriber are missing from the result. */
  @Transactional(readOnly = true)
  public Map<EventType, List<UUID>> findSubscribers(Set<EventType> events) {
    List<EventType> wanted = List.copyOf(events);
    return endpoints
        .findActiveSubscribers(
            wanted.stream().map(EventType::tenantId).toArray(UUID[]::new),
            wanted.stream().map(EventType::type).toArray(String[]::new))
        .stream()
        .collect(
            groupingBy(
                found -> new EventType(found.getTenantId(), found.getType()),
                mapping(EndpointRepository.Subscriber::getEndpointId, toList())));
  }

  @Transactional(readOnly = true)
  public boolean isActive(UUID endpointId) {
    return endpoints.findByIdAndStatusInAndDeletedAtIsNull(endpointId, RECEIVING).isPresent();
  }

  /** Also true for a paused one, but not for a deleted one. */
  @Transactional(readOnly = true)
  public boolean belongsTo(UUID tenantId, UUID endpointId) {
    return endpoints.findByIdAndTenantIdAndDeletedAtIsNull(endpointId, tenantId).isPresent();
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
