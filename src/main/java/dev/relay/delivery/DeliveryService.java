package dev.relay.delivery;

import dev.relay.common.error.NotFoundException;
import dev.relay.delivery.DeliveryRepository.AttemptView;
import dev.relay.delivery.DeliveryRepository.DeliveryView;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The delivery log that tenants can read. */
@Service
class DeliveryService {

  private final DeliveryRepository deliveries;

  DeliveryService(DeliveryRepository deliveries) {
    this.deliveries = deliveries;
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
}
