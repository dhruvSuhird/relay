package dev.relay.ingest;

import dev.relay.common.web.EventType;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.node.ObjectNode;

/** Request and response bodies for events. */
final class EventDtos {

  private EventDtos() {}

  record SendEventRequest(@EventType String type, @NotNull ObjectNode payload) {}

  record EventResponse(UUID id, String type, Instant createdAt) {

    static EventResponse of(AcceptedEvent event) {
      return new EventResponse(event.id(), event.type(), event.createdAt());
    }
  }
}
