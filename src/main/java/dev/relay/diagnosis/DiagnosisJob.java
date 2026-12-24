package dev.relay.diagnosis;

import dev.relay.common.logging.LogContext;
import dev.relay.diagnosis.DiagnosisRepository.Claimed;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Asks Google about one endpoint after the other. No database connection is held meanwhile. */
@Component
@KeyIsSet
class DiagnosisJob {

  private static final Logger log = LoggerFactory.getLogger(DiagnosisJob.class);

  private final DiagnosisRepository diagnoses;
  private final GeminiClient gemini;
  private final DiagnosisProperties properties;
  private final DiagnosisMetrics metrics;
  private final Clock clock;
  private volatile Instant quietUntil = Instant.MIN;

  DiagnosisJob(
      DiagnosisRepository diagnoses,
      GeminiClient gemini,
      DiagnosisProperties properties,
      DiagnosisMetrics metrics,
      Clock clock) {
    this.diagnoses = diagnoses;
    this.gemini = gemini;
    this.properties = properties;
    this.metrics = metrics;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${relay.diagnosis.poll-interval}")
  void run() {
    while (!clock.instant().isBefore(quietUntil)) {
      Claimed claimed = diagnoses.claimDue(clock.instant(), properties.firstPause()).orElse(null);
      if (claimed == null) {
        return;
      }
      try (var ids = LogContext.open().tenant(claimed.tenantId()).endpoint(claimed.endpointId())) {
        ask(claimed);
      }
    }
  }

  private void ask(Claimed claimed) {
    if (claimed.tries() > properties.maxTries()) {
      giveUp(claimed, "the instance that asked last has stopped");
      return;
    }
    try {
      Answer answer = metrics.time().record(() -> gemini.explain(claimed.evidence()));
      if (diagnoses.finish(claimed, answer, properties.model())) {
        metrics.done();
        log.info("Diagnosis ready");
      }
    } catch (NoAnswerException e) {
      // Google may be refusing everything, so don't let the other endpoints use up their tries.
      quietUntil = clock.instant().plus(properties.firstPause());
      if (claimed.tries() == properties.maxTries()) {
        giveUp(claimed, e.getMessage());
      } else {
        log.warn(
            "No diagnosis at try {} of {}: {}",
            claimed.tries(),
            properties.maxTries(),
            e.getMessage());
      }
    }
  }

  private void giveUp(Claimed claimed, String reason) {
    if (diagnoses.giveUp(claimed)) {
      metrics.failed();
      log.warn("Gave up on a diagnosis: {}", reason);
    }
  }
}
