package dev.relay.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Reads the list of URLs from Spring, so a new one can't be forgotten here. */
@ApiTest
class RoleApiTest {

  private static final List<String> READABLE =
      List.of(
          "GET /v1/endpoints",
          "GET /v1/endpoints/{id}",
          "GET /v1/endpoints/{id}/diagnosis",
          "GET /v1/deliveries",
          "GET /v1/deliveries/{id}/attempts");

  @Autowired Api api;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  private Api.Tenant tenant;
  private String viewer;

  @BeforeEach
  void createViewer() {
    tenant = api.createTenant();
    var created =
        api.post(
            tenant.key(), "/v1/api-keys", "{\"name\": \"Support\", \"role\": \"TENANT_VIEWER\"}");
    assertThat(created.status()).as(created.text()).isEqualTo(201);
    assertThat(created.string("/role")).isEqualTo("TENANT_VIEWER");
    viewer = created.string("/key");
  }

  @Test
  void aViewerIsRefusedEverythingExceptReading() {
    List<String> others = tenantUrls().filter(url -> !READABLE.contains(url)).toList();

    assertThat(others)
        .contains(
            "POST /v1/events",
            "POST /v1/endpoints",
            "PATCH /v1/endpoints/{id}",
            "DELETE /v1/endpoints/{id}",
            "POST /v1/deliveries/{id}/replay",
            "POST /v1/api-keys",
            "GET /v1/api-keys");
    assertThat(others).allSatisfy(url -> assertThat(call(viewer, url).status()).isEqualTo(403));
    assertThat(call(viewer, "POST /v1/not-there-yet").status()).isEqualTo(403);
    assertThat(call(viewer, "GET /v1/not-there-yet").status()).isEqualTo(403);
    assertThat(call(viewer, "GET /v1/endpoints/{id}/not-there-yet").status()).isEqualTo(403);
  }

  @Test
  void aViewerCanReadEndpointsAndDeliveries() {
    assertThat(tenantUrls()).containsAll(READABLE);
    // 404 means that the caller was let in: the ID is made up.
    assertThat(READABLE).allSatisfy(url -> assertThat(call(viewer, url).status()).isIn(200, 404));
  }

  @Test
  void anOwnerIsNeverRefused() {
    assertThat(tenantUrls())
        .allSatisfy(url -> assertThat(call(tenant.key(), url).status()).isNotIn(401, 403));
  }

  private Stream<String> tenantUrls() {
    return mappings.getHandlerMethods().keySet().stream()
        .flatMap(mapping ->
            mapping.getPatternValues().stream()
                .flatMap(path ->
                    mapping.getMethodsCondition().getMethods().stream()
                        .map(method -> method + " " + path)))
        .filter(url -> url.contains(" /v1/"));
  }

  private Api.Response call(String key, String url) {
    String[] parts = url.split(" ");
    String path = parts[1].replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
    return api.call(HttpMethod.valueOf(parts[0]), key, path);
  }
}
