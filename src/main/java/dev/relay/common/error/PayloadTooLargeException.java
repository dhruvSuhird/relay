package dev.relay.common.error;

/** The request body is over the size limit. Becomes a 413 response. */
public class PayloadTooLargeException extends RuntimeException {

  public PayloadTooLargeException(int maxBytes) {
    super("The request body must be at most " + maxBytes / 1024 + " KB");
  }
}
