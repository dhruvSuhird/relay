package dev.relay.endpoint;

import dev.relay.common.config.RelayProperties;
import dev.relay.common.crypto.SecretCipher;
import dev.relay.common.error.NotFoundException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class EndpointService {

  private final EndpointRepository endpoints;
  private final EndpointUrlPolicy urlPolicy;
  private final SigningSecretGenerator secrets;
  private final SecretCipher cipher;
  private final Clock clock;
  private final Duration secretOverlap;

  EndpointService(
      EndpointRepository endpoints,
      EndpointUrlPolicy urlPolicy,
      SigningSecretGenerator secrets,
      SecretCipher cipher,
      Clock clock,
      RelayProperties properties) {
    this.endpoints = endpoints;
    this.urlPolicy = urlPolicy;
    this.secrets = secrets;
    this.cipher = cipher;
    this.clock = clock;
    this.secretOverlap = properties.endpoints().secretOverlap();
  }

  @Transactional
  public EndpointWithSecret create(UUID tenantId, String url, List<String> eventTypes) {
    urlPolicy.check(url);
    Endpoint endpoint = new Endpoint(tenantId, url, distinct(eventTypes), clock.instant());
    String secret = secrets.generate();
    endpoint.setEncryptedSecret(cipher.encrypt(secret, endpoint.getId()));
    return new EndpointWithSecret(endpoints.save(endpoint), secret);
  }

  @Transactional(readOnly = true)
  public Page<Endpoint> list(UUID tenantId, Pageable pageable) {
    return endpoints.findByTenantIdAndDeletedAtIsNull(tenantId, pageable);
  }

  @Transactional(readOnly = true)
  public Endpoint get(UUID tenantId, UUID id) {
    return find(tenantId, id);
  }

  /** Null means "leave unchanged". */
  @Transactional
  public Endpoint update(
      UUID tenantId, UUID id, String url, List<String> eventTypes, EndpointStatus status) {
    Endpoint endpoint = find(tenantId, id);
    Instant now = clock.instant();
    if (url != null) {
      urlPolicy.check(url);
      endpoint.changeUrl(url, now);
    }
    if (eventTypes != null) {
      endpoint.changeEventTypes(distinct(eventTypes), now);
    }
    if (status != null) {
      endpoint.changeStatus(status, now);
    }
    return endpoint;
  }

  /**
   * Issues a new signing secret. The old one keeps working for a while, so that the subscriber can
   * switch without losing a delivery.
   */
  @Transactional
  public EndpointWithSecret rotateSecret(UUID tenantId, UUID id) {
    // Without this lock, two rotations at once could return a secret that is never used.
    Endpoint endpoint =
        endpoints.findAndLock(id, tenantId).orElseThrow(() -> new NotFoundException("Endpoint"));
    String secret = secrets.generate();
    Instant now = clock.instant();
    endpoint.rotateSecret(cipher.encrypt(secret, id), now, now.plus(secretOverlap));
    return new EndpointWithSecret(endpoint, secret);
  }

  @Transactional
  public void delete(UUID tenantId, UUID id) {
    find(tenantId, id).delete(clock.instant());
  }

  private Endpoint find(UUID tenantId, UUID id) {
    return endpoints
        .findByIdAndTenantIdAndDeletedAtIsNull(id, tenantId)
        .orElseThrow(() -> new NotFoundException("Endpoint"));
  }

  private static List<String> distinct(List<String> eventTypes) {
    return eventTypes.stream().distinct().toList();
  }
}
