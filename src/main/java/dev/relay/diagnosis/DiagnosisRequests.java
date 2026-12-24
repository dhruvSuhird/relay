package dev.relay.diagnosis;

import dev.relay.common.persistence.UuidV7;
import dev.relay.delivery.AttemptFailed;
import dev.relay.delivery.RecentAttempts;
import dev.relay.diagnosis.DiagnosisRepository.Previous;
import dev.relay.diagnosis.DiagnosisRepository.Used;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Notices endpoints that keep failing and notes down that they need a diagnosis. {@link
 * DiagnosisJob} does the asking, so that no delivery ever waits for Google.
 */
@Component
@KeyIsSet
class DiagnosisRequests {

  private static final Duration DAY = Duration.ofDays(1);

  private final DiagnosisRepository diagnoses;
  private final RecentAttempts attempts;
  private final DiagnosisProperties properties;
  private final DiagnosisMetrics metrics;
  private final Clock clock;

  DiagnosisRequests(
      DiagnosisRepository diagnoses,
      RecentAttempts attempts,
      DiagnosisProperties properties,
      DiagnosisMetrics metrics,
      Clock clock) {
    this.diagnoses = diagnoses;
    this.attempts = attempts;
    this.properties = properties;
    this.metrics = metrics;
    this.clock = clock;
  }

  @EventListener
  @Transactional
  public void onFailure(AttemptFailed failure) {
    Instant now = clock.instant();
    UUID endpointId = failure.endpointId();
    Evidence evidence = needsOne(endpointId, now);
    if (evidence == null) {
      return;
    }
    diagnoses.lockForAdding();
    // Look again: while this waited for the lock, someone else may have done the same.
    if (askedRecently(diagnoses.findNewest(endpointId).orElse(null), now)) {
      return;
    }
    Used used = diagnoses.countSince(now.minus(DAY), failure.tenantId());
    boolean refused =
        used.byTenant() >= properties.limits().perTenantPerDay()
            || used.total() >= properties.limits().totalPerDay();
    if (refused) {
      metrics.refused();
    }
    diagnoses.add(
        UuidV7.at(now),
        failure.tenantId(),
        endpointId,
        refused ? DiagnosisStatus.REFUSED : DiagnosisStatus.WAITING,
        evidence,
        now);
  }

  /** Null if there is no need. The quickest checks come first, because most failures end here. */
  private Evidence needsOne(UUID endpointId, Instant now) {
    Previous previous = diagnoses.findNewest(endpointId).orElse(null);
    if (askedRecently(previous, now)) {
      return null;
    }
    Evidence evidence = Evidence.of(attempts.latest(endpointId, properties.maxFailuresSent()), now);
    if (evidence.failures().size() < properties.failuresInARow()) {
      return null;
    }
    return alreadyExplained(previous, evidence, endpointId) ? null : evidence;
  }

  private boolean askedRecently(Previous previous, Instant now) {
    return previous != null
        && previous.createdAt().isAfter(now.minus(properties.limits().pausePerEndpoint()));
  }

  /** Still the same problem as last time, so another answer would say nothing new. */
  private boolean alreadyExplained(Previous previous, Evidence evidence, UUID endpointId) {
    return previous != null
        && previous.status() != DiagnosisStatus.REFUSED
        && evidence.addsNothingTo(previous.evidence(), properties.failuresInARow())
        && !attempts.workedSince(endpointId, previous.createdAt());
  }
}
