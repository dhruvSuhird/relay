package dev.relay.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.tenant.TenantDtos.CreatedApiKeyResponse;
import dev.relay.tenant.TenantDtos.CreatedTenantResponse;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TenantDtosTest {

  /** Spring logs response bodies with toString when web logging is turned up. */
  @Test
  void responsesNeverPrintTheKey() {
    var key =
        new CreatedApiKeyResponse(
            UUID.randomUUID(), "CI", "0123456789ab", Role.TENANT_OWNER, Instant.now(), "rly_full");

    assertThat(key.toString()).contains("0123456789ab").doesNotContain("rly_full");
    assertThat(new CreatedTenantResponse(null, key).toString()).doesNotContain("rly_full");
  }
}
