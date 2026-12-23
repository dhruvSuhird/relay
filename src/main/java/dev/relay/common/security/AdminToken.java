package dev.relay.common.security;

import java.time.Instant;

record AdminToken(String token, Instant expiresAt) {

  @Override
  public String toString() {
    return "AdminToken[expiresAt=" + expiresAt + "]";
  }
}
