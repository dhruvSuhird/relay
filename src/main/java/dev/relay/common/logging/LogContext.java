package dev.relay.common.logging;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;

/**
 * Attaches IDs to every line that this thread logs, until it is closed. The event ID is the one
 * that connects a request with everything that happens later, because each Kafka message contains
 * it.
 */
public final class LogContext implements AutoCloseable {

  static final String REQUEST = "requestId";

  private final Map<String, String> previous = new HashMap<>();

  private LogContext() {}

  public static LogContext open() {
    return new LogContext();
  }

  public LogContext tenant(UUID id) {
    return put("tenantId", id);
  }

  public LogContext event(UUID id) {
    return put("eventId", id);
  }

  public LogContext endpoint(UUID id) {
    return put("endpointId", id);
  }

  public LogContext delivery(UUID id) {
    return put("deliveryId", id);
  }

  LogContext request(UUID id) {
    return put(REQUEST, id);
  }

  private LogContext put(String name, UUID id) {
    if (id != null) {
      previous.putIfAbsent(name, MDC.get(name));
      MDC.put(name, id.toString());
    }
    return this;
  }

  @Override
  public void close() {
    previous.forEach((name, value) -> {
      if (value == null) {
        MDC.remove(name);
      } else {
        MDC.put(name, value);
      }
    });
  }
}
