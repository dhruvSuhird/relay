package dev.relay.common.security;

import java.util.UUID;

/** Who is calling. Controllers take the tenant from here, never from the request. */
public record TenantPrincipal(UUID tenantId, UUID apiKeyId, String role) {}
