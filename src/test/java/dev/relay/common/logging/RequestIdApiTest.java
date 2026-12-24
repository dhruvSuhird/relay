package dev.relay.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;

@ApiTest
class RequestIdApiTest {

  private static final String HEADER = "Relay-Request-Id";

  @Autowired Api api;

  /** Refused requests need one too: those are the ones that people ask about. */
  @Test
  void everyResponseHasItsOwnId() {
    var tenant = api.createTenant();

    String first = api.get(tenant.key(), "/v1/endpoints").raw().getHeader(HEADER);
    String refused = api.get(null, "/v1/endpoints").raw().getHeader(HEADER);

    assertThat(first).isNotBlank();
    assertThat(refused).isNotBlank().isNotEqualTo(first);
    assertThat(MDC.get("requestId")).isNull();
  }
}
