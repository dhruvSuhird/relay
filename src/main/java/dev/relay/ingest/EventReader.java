package dev.relay.ingest;

import java.util.UUID;
import org.springframework.stereotype.Service;

/** Lets other modules read an accepted event, since Kafka messages leave out the payload. */
@Service
public class EventReader {

  private final EventRepository events;

  EventReader(EventRepository events) {
    this.events = events;
  }

  public EventContent read(UUID eventId) {
    return events.read(eventId);
  }
}
