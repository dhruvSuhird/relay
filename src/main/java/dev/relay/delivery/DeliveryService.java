package dev.relay.delivery;

import dev.relay.common.error.ConflictException;
import dev.relay.common.error.NotFoundException;
import dev.relay.delivery.DeliveryRepository.AttemptView;
import dev.relay.delivery.DeliveryRepository.DeliveryView;
import dev.relay.endpoint.EndpointDirectory;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What tenants can see and do with their deliveries. */
@Service
class DeliveryService {

  private final DeliveryRepository deliveries;
  private final EndpointDirectory endpoints;
  private final Clock clock;

  DeliveryService(DeliveryRepository deliveries, EndpointDirectory endpoints, Clock clock) {
    this.deliveries = deliveries;
    this.endpoints = endpoints;
    this.clock = clock;
  }

  /** A null status means all of them. */
  @Transactional(readOnly = true)
  public Page<DeliveryView> list(UUID tenantId, DeliveryStatus status, Pageable page) {
    return new PageImpl<>(
        deliveries.list(tenantId, status, page.getPageSize(), page.getOffset()),
        page,
        deliveries.count(tenantId, status));
  }

  @Transactional(readOnly = true)
  public List<AttemptView> attempts(UUID tenantId, UUID deliveryId) {
    if (!deliveries.exists(tenantId, deliveryId)) {
      throw new NotFoundException("Delivery");
    }
    return deliveries.attempts(deliveryId);
  }

  /** Sends a dead delivery again, with as many new attempts as the first time. */
  @Transactional
  public DeliveryView replay(UUID tenantId, UUID deliveryId) {
    DeliveryView delivery = find(tenantId, deliveryId);
    // Checked first because it would only fail again, without an attempt.
    if (delivery.status() == DeliveryStatus.DEAD && !endpoints.isActive(delivery.endpointId())) {
      throw new ConflictException("The endpoint is paused or deleted");
    }
    if (!deliveries.replay(tenantId, deliveryId, clock.instant())) {
      throw new ConflictException("Only a delivery with the status DEAD can be replayed");
    }
    return find(tenantId, deliveryId);
  }

  private DeliveryView find(UUID tenantId, UUID deliveryId) {
    return deliveries
        .find(tenantId, deliveryId)
        .orElseThrow(() -> new NotFoundException("Delivery"));
  }
}
