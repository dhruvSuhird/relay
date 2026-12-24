package dev.relay.ingest;

import dev.relay.common.error.UnprocessableException;
import dev.relay.common.persistence.UuidV7;
import dev.relay.ingest.EventRepository.StoredEvent;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The transaction in which an event is accepted. */
@Component
class EventStore {

  private final EventRepository events;
  private final OutboxRepository outbox;
  private final Clock clock;

  EventStore(EventRepository events, OutboxRepository outbox, Clock clock) {
    this.events = events;
    this.outbox = outbox;
    this.clock = clock;
  }

  /**
   * Saves the event and its outbox row together, or neither. Kafka isn't involved here, so an
   * outage there can't lose an event or fail the request.
   */
  @Transactional
  public AcceptedEvent save(UUID tenantId, String idempotencyKey, String type, String payload) {
    Instant now = clock.instant();
    UUID id = UuidV7.at(now);
    if (events.insertIfNew(id, tenantId, idempotencyKey, type, payload, now)) {
      outbox.add(id, now);
      return new AcceptedEvent(id, type, now, false);
    }
    StoredEvent original = events.findByKey(tenantId, idempotencyKey, type, payload);
    if (!original.sameContent()) {
      throw new UnprocessableException(
          "This idempotency key was already used for a different event");
    }
    return new AcceptedEvent(original.id(), original.type(), original.createdAt(), true);
  }
}
