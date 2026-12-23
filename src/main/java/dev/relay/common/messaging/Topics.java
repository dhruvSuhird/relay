package dev.relay.common.messaging;

/** Topic names, as constants so that annotations can use them. */
public final class Topics {

  /** Accepted events. Key: tenant ID. */
  public static final String EVENTS = "relay.events";

  /** One message per event per endpoint. Key: endpoint ID. */
  public static final String DELIVERIES = "relay.deliveries";

  /** Deliveries that Relay has given up on. Key: endpoint ID. */
  public static final String DEAD_LETTER = "relay.dead-letter";

  private Topics() {}
}
