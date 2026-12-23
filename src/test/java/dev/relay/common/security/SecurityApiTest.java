package dev.relay.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;

@ApiTest
class SecurityApiTest {

  private static final String WELL_FORMED_UNKNOWN_KEY = "rly_000000000000_" + "x".repeat(43);

  @Autowired Api api;

  @ParameterizedTest
  @CsvSource({
    "/admin/tenants",
    "/admin/token",
    "/v1/api-keys",
    "/v1/endpoints",
    "/v1/events",
    "/actuator/env",
    "/nowhere"
  })
  void rejectsRequestsWithoutAKey(String path) {
    var response = api.get(null, path);

    assertThat(response.status()).isEqualTo(401);
    assertThat(response.raw().getContentType()).isEqualTo("application/problem+json");
    assertThat(response.raw().getHeader("WWW-Authenticate")).isEqualTo("Bearer");
  }

  @Test
  void everyKindOfBadKeyGetsTheSameAnswer() {
    var tenant = api.createTenant();
    String wrongSecret = tenant.key().substring(0, 17) + "x".repeat(43);

    String missing = api.get(null, "/v1/endpoints").text();

    for (String key : new String[] {"garbage", WELL_FORMED_UNKNOWN_KEY, wrongSecret}) {
      var response = api.get(key, "/v1/endpoints");
      assertThat(response.status()).isEqualTo(401);
      assertThat(response.text()).isEqualTo(missing);
    }
  }

  @Test
  void aTenantKeyCannotUseTheAdminApi() {
    var tenant = api.createTenant();

    assertThat(api.get(tenant.key(), "/admin/tenants").status()).isEqualTo(401);
    assertThat(api.get(tenant.key(), "/v1/endpoints").status()).isEqualTo(200);
  }

  @Test
  void theAdminKeyOnlyGetsAToken() {
    var response = api.post(Api.ADMIN_KEY, "/admin/token", null);

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.raw().getHeader("Cache-Control")).contains("no-store");
    assertThat(api.get(Api.ADMIN_KEY, "/admin/tenants").status()).isEqualTo(401);
    assertThat(api.get(Api.ADMIN_KEY, "/v1/endpoints").status()).isEqualTo(401);
    assertThat(api.get(response.string("/token"), "/admin/tenants").status()).isEqualTo(200);
  }

  /** Otherwise a leaked token could be renewed forever. */
  @Test
  void aTokenCannotGetAnotherToken() {
    assertThat(api.post(api.adminToken(), "/admin/token", null).status()).isEqualTo(401);
  }

  @Test
  void neitherATenantKeyNorAnAdminTokenWorksInTheWrongPlace() {
    var tenant = api.createTenant();

    assertThat(api.post(tenant.key(), "/admin/token", null).status()).isEqualTo(401);
    assertThat(api.get(api.adminToken(), "/v1/endpoints").status()).isEqualTo(401);
  }

  @Test
  void healthIsPublic() {
    var response = api.get(null, "/actuator/health");

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.string("/status")).isEqualTo("UP");
  }
}
