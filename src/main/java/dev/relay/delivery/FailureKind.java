package dev.relay.delivery;

import java.util.Arrays;

/**
 * Every reason why an attempt can fail that has to do with the endpoint. The texts are saved with
 * the attempt and shown to tenants. An attempt read later gets its kind back from them, so nothing
 * but these fixed values can reach other modules.
 */
public enum FailureKind {
  /** The endpoint answered, but not with 2xx. */
  BAD_STATUS("The endpoint answered"),
  TIMED_OUT("Timed out waiting for the endpoint"),
  HOST_NOT_FOUND("The endpoint's host name could not be found"),
  NOT_PUBLIC("The endpoint is not a public address"),
  NO_SECURE_CONNECTION("No secure connection (TLS) could be made to the endpoint"),
  NOT_CONNECTED("Could not connect to the endpoint"),
  CONNECTION_BROKE("The connection to the endpoint broke"),
  /** Saved by a version of Relay with other texts. */
  OTHER("Failed for another reason");

  private final String text;

  FailureKind(String text) {
    this.text = text;
  }

  String text() {
    return text;
  }

  static FailureKind of(Integer statusCode, String error) {
    if (statusCode != null) {
      return BAD_STATUS;
    }
    return Arrays.stream(values())
        .filter(kind -> kind.text.equals(error))
        .findFirst()
        .orElse(OTHER);
  }
}
