package dev.relay.tenant;

public enum Role {
  TENANT_OWNER,
  /** May only read endpoints and deliveries. SecurityConfig has the list of URLs. */
  TENANT_VIEWER
}
