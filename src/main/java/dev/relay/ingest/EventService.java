package dev.relay.ingest;

import dev.relay.common.error.InvalidFieldException;
import dev.relay.common.error.UnprocessableException;
import dev.relay.common.persistence.UuidV7;
import dev.relay.ingest.EventRepository.StoredEvent;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
class EventService {

  /** SQL error codes starting with 22 mean that the value itself can't be stored. */
  private static final String DATA_EXCEPTION = "22";

  private final EventRepository events;
  private final OutboxRepository outbox;
  private final JsonMapper json;
  private final Clock clock;

  EventService(EventRepository events, OutboxRepository outbox, JsonMapper json, Clock clock) {
    this.events = events;
    this.outbox = outbox;
    this.json = json;
    this.clock = clock;
  }

  /**
   * Saves the event and its outbox row together, or neither. Kafka isn't involved here, so an
   * outage there can't lose an event or fail the request.
   */
  @Transactional
  public AcceptedEvent accept(
      UUID tenantId, String idempotencyKey, String type, ObjectNode payload) {
    Instant now = clock.instant();
    UUID id = UuidV7.at(now);
    String payloadJson = json.writeValueAsString(payload);
    if (insertIfNew(id, tenantId, idempotencyKey, type, payloadJson, now)) {
      outbox.add(id, now);
      return new AcceptedEvent(id, type, now, false);
    }
    StoredEvent original = events.findByKey(tenantId, idempotencyKey, type, payloadJson);
    if (!original.sameContent()) {
      throw new UnprocessableException(
          "This idempotency key was already used for a different event");
    }
    return new AcceptedEvent(original.id(), original.type(), original.createdAt(), true);
  }

  private boolean insertIfNew(
      UUID id, UUID tenantId, String idempotencyKey, String type, String payload, Instant now) {
    try {
      return events.insertIfNew(id, tenantId, idempotencyKey, type, payload, now);
    } catch (DataIntegrityViolationException e) {
      if (e.getMostSpecificCause() instanceof SQLException cause
          && cause.getSQLState() != null
          && cause.getSQLState().startsWith(DATA_EXCEPTION)) {
        throw new InvalidFieldException(
            "payload", "contains a NUL character or a number that is too large to store");
      }
      throw e;
    }
  }
}
