package dev.relay.diagnosis;

import dev.relay.common.error.NotFoundException;
import dev.relay.delivery.RecentAttempts;
import dev.relay.diagnosis.DiagnosisRepository.Finished;
import dev.relay.endpoint.EndpointDirectory;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class DiagnosisService {

  /**
   * @param basedOn the failures that the AI saw
   * @param workedSince whether the endpoint has accepted a delivery since then
   */
  record Diagnosis(
      UUID endpointId,
      String summary,
      String likelyCause,
      List<String> nextSteps,
      List<Evidence.Count> basedOn,
      boolean workedSince,
      boolean writtenByAi,
      String model,
      Instant createdAt) {}

  private final DiagnosisRepository diagnoses;
  private final EndpointDirectory endpoints;
  private final RecentAttempts attempts;

  DiagnosisService(
      DiagnosisRepository diagnoses, EndpointDirectory endpoints, RecentAttempts attempts) {
    this.diagnoses = diagnoses;
    this.endpoints = endpoints;
    this.attempts = attempts;
  }

  @Transactional(readOnly = true)
  public Diagnosis latest(UUID tenantId, UUID endpointId) {
    if (!endpoints.belongsTo(tenantId, endpointId)) {
      throw new NotFoundException("Endpoint");
    }
    Finished found =
        diagnoses
            .findNewestAnswer(endpointId)
            .orElseThrow(() -> new NotFoundException("Diagnosis"));
    return new Diagnosis(
        endpointId,
        found.answer().summary(),
        found.answer().likelyCause(),
        found.answer().nextSteps(),
        found.evidence().counts(),
        attempts.workedSince(endpointId, found.createdAt()),
        true,
        found.model(),
        found.createdAt());
  }
}
