package dev.relay.common.error;

import java.time.Duration;

public class TooManyRequestsException extends RuntimeException {

  private final Duration wait;

  public TooManyRequestsException(Duration wait) {
    super("Too many requests; slow down");
    this.wait = wait;
  }

  Duration waitTime() {
    return wait;
  }
}
