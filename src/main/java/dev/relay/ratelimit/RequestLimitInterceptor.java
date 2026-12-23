package dev.relay.ratelimit;

import dev.relay.common.error.TooManyRequestsException;
import dev.relay.common.security.TenantPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.web.servlet.HandlerInterceptor;

/** Runs after sign-in, because the tenant must be known, and before the request body is read. */
class RequestLimitInterceptor implements HandlerInterceptor {

  private final RateLimiter limiter;

  RequestLimitInterceptor(RateLimiter limiter) {
    this.limiter = limiter;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (request.getUserPrincipal() instanceof Authentication caller
        && caller.getPrincipal() instanceof TenantPrincipal tenant) {
      limiter
          .waitBeforeRequest(tenant.tenantId())
          .ifPresent(wait -> {
            throw new TooManyRequestsException(wait);
          });
    }
    return true;
  }
}
