package dev.relay.delivery;

/**
 * What happened to one attempt.
 *
 * @param statusCode the subscriber's answer, or null if there was none
 * @param error why the attempt failed, or null if it succeeded
 */
record SendResult(Integer statusCode, String error, long latencyMs) {

  boolean succeeded() {
    return error == null;
  }
}
