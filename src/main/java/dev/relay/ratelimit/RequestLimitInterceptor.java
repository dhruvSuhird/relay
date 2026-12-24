package dev.relay.ratelimit;

import dev.relay.common.error.TooManyRequestsException;
import dev.relay.common.security.TenantPrincipal;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.web.servlet.HandlerInterceptor;

/** Runs after sign-in, because the tenant must be known, and before the request body is read. */
class RequestLimitInterceptor implements HandlerInterceptor {

  private final RateLimiter limiter;
  private final Counter refused;

  RequestLimitInterceptor(RateLimiter limiter, MeterRegistry metrics) {
    this.limiter = limiter;
    this.refused = metrics.counter("relay.requests.refused");
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (request.getUserPrincipal() instanceof Authentication caller
        && caller.getPrincipal() instanceof TenantPrincipal tenant) {
      limiter
          .waitBeforeRequest(tenant.tenantId())
          .ifPresent(wait -> {
            refused.increment();
            throw new TooManyRequestsException(wait);
          });
    }
    return true;
  }
}
