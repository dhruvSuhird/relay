package dev.relay.delivery;

import dev.relay.delivery.DeliveryProperties.Breaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * One circuit breaker per endpoint. It stops sending to an endpoint that keeps failing, and lets
 * one request through from time to time to find out whether it works again.
 *
 * <p>The state is only in memory: each instance finds out for itself, and a restart forgets it.
 */
class EndpointBreakers {

  enum Answer {
    SEND,
    /** The endpoint keeps failing. */
    SKIP,
    /** The request that tests the endpoint is still running. */
    WAIT
  }

  private final CircuitBreakerRegistry breakers;

  EndpointBreakers(Breaker settings) {
    this.breakers =
        CircuitBreakerRegistry.of(
            CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(settings.window())
                .minimumNumberOfCalls(settings.minimumAttempts())
                .failureRateThreshold(settings.failurePercent())
                .waitDurationInOpenState(settings.openFor())
                .permittedNumberOfCallsInHalfOpenState(1)
                .build());
  }

  /** After {@link Answer#SEND}, call either {@link #record} or {@link #cancel}. */
  Answer ask(UUID endpointId) {
    CircuitBreaker breaker = breaker(endpointId);
    if (breaker.tryAcquirePermission()) {
      return Answer.SEND;
    }
    return breaker.getState() == State.OPEN ? Answer.SKIP : Answer.WAIT;
  }

  /**
   * @return whether the endpoint counts as failing now
   */
  boolean record(UUID endpointId, boolean succeeded) {
    CircuitBreaker breaker = breaker(endpointId);
    // How long it took doesn't matter: slow endpoints are limited by their tenant's slots.
    if (succeeded) {
      breaker.onSuccess(0, TimeUnit.MILLISECONDS);
    } else {
      breaker.onError(0, TimeUnit.MILLISECONDS, new FailedAttempt());
    }
    return breaker.getState() == State.OPEN;
  }

  /** Nothing was sent, so there is nothing to learn from it. */
  void cancel(UUID endpointId) {
    breaker(endpointId).releasePermission();
  }

  private CircuitBreaker breaker(UUID endpointId) {
    return breakers.circuitBreaker(endpointId.toString());
  }

  /** The library wants an exception. Without a stack trace it costs almost nothing. */
  private static class FailedAttempt extends RuntimeException {

    FailedAttempt() {
      super(null, null, false, false);
    }
  }
}
