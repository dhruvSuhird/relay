package dev.relay.common.messaging;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Reads Kafka messages, and marks the ones that can never be read so that they are skipped. */
@Component
public class MessageReader {

  static class UnreadableMessageException extends RuntimeException {

    UnreadableMessageException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  private final JsonMapper json;

  MessageReader(JsonMapper json) {
    this.json = json;
  }

  /**
   * @param message may be null, because Kafka allows messages without a value
   */
  public <T> T read(String message, Class<T> type) {
    T value;
    try {
      value = message == null ? null : json.readValue(message, type);
    } catch (JacksonException e) {
      throw new UnreadableMessageException("Not a valid " + type.getSimpleName(), e);
    }
    if (value == null) {
      throw new UnreadableMessageException("Empty " + type.getSimpleName(), null);
    }
    return value;
  }
}
