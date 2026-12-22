package dev.relay.common.error;

/** The request is well formed but contradicts an earlier one. Becomes a 422 response. */
public class UnprocessableException extends RuntimeException {

  public UnprocessableException(String message) {
    super(message);
  }
}
