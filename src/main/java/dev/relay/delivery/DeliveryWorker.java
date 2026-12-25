package dev.relay.delivery;

import com.fasterxml.jackson.annotation.JsonRawValue;
import dev.relay.common.crypto.SecretDecryptionException;
import dev.relay.delivery.DeliveryMetrics.Outcome;
import dev.relay.delivery.DeliveryMetrics.Reason;
import dev.relay.delivery.DeliveryStore.SavedAttempt;
import dev.relay.endpoint.DeliveryTarget;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.ingest.EventContent;
import dev.relay.ingest.EventReader;
import dev.relay.ratelimit.RateLimiter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Sends one delivery: claim it, sign it, send it, record what happened. */
@Component
class DeliveryWorker {

  private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

  private final DeliveryStore deliveries;
  private final EndpointDirectory endpoints;
  private final EventReader events;
  private final WebhookSender sender;
  private final RateLimiter limiter;
  private final EndpointBreakers breakers;
  private final DeliveryMetrics metrics;
  private final ApplicationEventPublisher publisher;
  private final JsonMapper json;
  private final Clock clock;

  DeliveryWorker(
      DeliveryStore deliveries,
      EndpointDirectory endpoints,
      EventReader events,
      WebhookSender sender,
      RateLimiter limiter,
      EndpointBreakers breakers,
      DeliveryMetrics metrics,
      ApplicationEventPublisher publisher,
      JsonMapper json,
      Clock clock) {
    this.deliveries = deliveries;
    this.endpoints = endpoints;
    this.events = events;
    this.sender = sender;
    this.limiter = limiter;
    this.breakers = breakers;
    this.metrics = metrics;
    this.publisher = publisher;
    this.json = json;
    this.clock = clock;
  }

  /**
   * Claims a delivery if it may be sent now. The claim is saved before this returns.
   *
   * @return what is left to do, which takes as long as the subscriber needs; empty if nothing is
   */
  Optional<Runnable> prepare(DeliveryMessage message) {
    switch (breakers.ask(message.endpointId())) {
      case SEND -> {}
      case WAIT -> {
        deliveries.postpone(message.deliveryId());
        metrics.postponed(Reason.BREAKER_TEST);
        return Optional.empty();
      }
      case SKIP -> {
        // Uses up an attempt. Otherwise deliveries to an endpoint that is gone would never end.
        String reason = "Not sent, because the endpoint keeps failing";
        deliveries
            .skip(message.deliveryId(), reason)
            .ifPresent(attempt -> report(attempt, Outcome.SKIPPED, reason));
        return Optional.empty();
      }
    }
    Optional<Claim> claim = Optional.empty();
    try {
      if (limiter.allowDelivery(message.tenantId())) {
        claim = deliveries.claim(message.deliveryId());
      } else {
        deliveries.postpone(message.deliveryId());
        metrics.postponed(Reason.RATE);
      }
    } finally {
      if (claim.isEmpty()) {
        breakers.cancel(message.endpointId());
      }
    }
    return claim.map(c -> () -> process(c, message.tenantId()));
  }

  private void process(Claim claim, UUID tenantId) {
    UUID endpointId = claim.endpointId();
    boolean sent = false;
    try {
      // Looked up now rather than at fan-out, so a changed URL or a pause takes effect at once.
      DeliveryTarget target = endpoints.findTarget(endpointId).orElse(null);
      if (target == null) {
        deliveries.abandon(claim, "The endpoint was paused or deleted before sending");
        log.info("Given up, because the endpoint was paused or deleted before sending");
        return;
      }
      EventContent event = events.read(claim.eventId());
      SendResult result = send(target, event);
      boolean failing = breakers.record(endpointId, result.succeeded());
      sent = true;
      metrics.responseTook(Duration.ofMillis(result.latencyMs()));
      finish(claim, result, event.createdAt());
      if (failing) {
        endpoints.markFailing(endpointId);
      } else if (result.succeeded() && target.failing()) {
        endpoints.markRecovered(endpointId);
      }
      if (!result.succeeded()) {
        announce(new AttemptFailed(tenantId, endpointId));
      }
    } catch (SecretDecryptionException e) {
      log.error("Can't read the signing secret of endpoint {}", endpointId, e);
      finish(
          claim,
          new SendResult(null, "Relay could not read the endpoint's signing secret", null),
          null);
    } finally {
      if (!sent) {
        breakers.cancel(endpointId);
      }
    }
  }

  /** Listeners are extras, so a problem there must not look like a problem with the delivery. */
  private void announce(AttemptFailed failure) {
    try {
      publisher.publishEvent(failure);
    } catch (RuntimeException e) {
      log.warn("Can't look into the failures of an endpoint", e);
    }
  }

  /** Counts and logs only what was really saved. */
  private void finish(Claim claim, SendResult result, Instant acceptedAt) {
    SavedAttempt attempt = deliveries.finish(claim, result).orElse(null);
    if (attempt == null) {
      return;
    }
    if (!result.succeeded()) {
      report(attempt, Outcome.FAILED, result.error());
      return;
    }
    report(attempt, Outcome.SUCCEEDED, "status " + result.statusCode());
    if (!claim.replayed()) {
      metrics.deliveredAfter(Duration.between(acceptedAt, clock.instant()));
    }
  }

  private void report(SavedAttempt attempt, Outcome outcome, String what) {
    metrics.attempt(outcome);
    log.info("Attempt {}: {}; now {}", attempt.number(), what, attempt.status());
  }

  private SendResult send(DeliveryTarget target, EventContent event) {
    byte[] body =
        json.writeValueAsBytes(
            new WebhookBody(event.id(), event.type(), event.createdAt(), event.payload()));
    long timestamp = clock.instant().getEpochSecond();
    Map<String, String> headers =
        Map.of(
            "Content-Type", "application/json",
            "User-Agent", "Relay/1",
            "Relay-Event-Id", event.id().toString(),
            "Relay-Timestamp", String.valueOf(timestamp),
            "Relay-Signature", WebhookSigner.sign(target.signingSecrets(), timestamp, body));
    return sender.send(target.url(), headers, body);
  }

  /** The payload is already JSON text, so it is inserted as is rather than parsed again. */
  private record WebhookBody(
      UUID id, String type, Instant createdAt, @JsonRawValue String payload) {}
}
