package dev.relay.endpoint;

public enum EndpointStatus {
  ACTIVE,
  /** Switched off by the tenant. */
  PAUSED,
  /** Set by Relay itself when deliveries keep failing. */
  FAILING
}
