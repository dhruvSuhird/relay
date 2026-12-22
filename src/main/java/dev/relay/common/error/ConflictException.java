package dev.relay.common.error;

/** The request is valid but the current state doesn't allow it. Becomes a 409 response. */
public class ConflictException extends RuntimeException {

  public ConflictException(String message) {
    super(message);
  }
}
