package dev.relay.common.security;

import java.util.Optional;

/** Implemented by the tenant module, so {@code common} doesn't depend on it. */
public interface TenantAuthenticator {

  Optional<TenantPrincipal> authenticate(String apiKey);
}
