package dev.relay.tenant;

public enum TenantStatus {
  ACTIVE,
  /** All of the tenant's keys stop working until it is active again. */
  SUSPENDED
}
