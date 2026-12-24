package dev.relay.ingest;

import dev.relay.common.logging.LogContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
class EventService {

  private static final Logger log = LoggerFactory.getLogger(EventService.class);

  private final EventStore store;
  private final JsonMapper json;
  private final Counter accepted;
  private final Counter repeated;

  EventService(EventStore store, JsonMapper json, MeterRegistry metrics) {
    this.store = store;
    this.json = json;
    this.accepted = metrics.counter("relay.events.accepted", "result", "new");
    this.repeated = metrics.counter("relay.events.accepted", "result", "repeated");
  }

  /** Counts and logs only what is really saved, so after the transaction has ended. */
  public AcceptedEvent accept(
      UUID tenantId, String idempotencyKey, String type, ObjectNode payload) {
    PayloadPolicy.check(payload);
    AcceptedEvent event =
        store.save(tenantId, idempotencyKey, type, json.writeValueAsString(payload));
    try (var ids = LogContext.open().tenant(tenantId).event(event.id())) {
      if (event.replayed()) {
        repeated.increment();
        log.info("Event accepted again; nothing new was saved");
      } else {
        accepted.increment();
        log.info("Event accepted");
      }
    }
    return event;
  }
}
