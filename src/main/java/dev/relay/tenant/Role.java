package dev.relay.tenant;

public enum Role {
  TENANT_OWNER,
  /** Not issued yet: read-only access arrives with the role rules in Milestone 5. */
  TENANT_VIEWER
}
