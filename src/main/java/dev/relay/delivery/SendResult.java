package dev.relay.delivery;

/**
 * What happened to one attempt.
 *
 * @param statusCode the subscriber's answer, or null if there was none
 * @param error why the attempt failed, or null if it succeeded
 * @param latencyMs null if nothing was sent, or nobody knows because the worker died
 */
record SendResult(Integer statusCode, String error, Long latencyMs) {

  boolean succeeded() {
    return error == null;
  }
}
