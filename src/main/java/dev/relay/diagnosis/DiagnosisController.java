package dev.relay.diagnosis;

import dev.relay.common.security.TenantPrincipal;
import dev.relay.diagnosis.DiagnosisService.Diagnosis;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/v1/endpoints/{id}/diagnosis", produces = MediaType.APPLICATION_JSON_VALUE)
class DiagnosisController {

  private final DiagnosisService diagnoses;

  DiagnosisController(DiagnosisService diagnoses) {
    this.diagnoses = diagnoses;
  }

  @GetMapping
  Diagnosis latest(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
    return diagnoses.latest(caller.tenantId(), id);
  }
}
