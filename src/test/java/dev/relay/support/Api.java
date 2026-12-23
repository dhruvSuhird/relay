package dev.relay.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sends requests the way a client would. A null key means no Authorization header. */
@TestComponent
public class Api {

  public static final String ADMIN_KEY = "test-admin-key-0123456789-0123456789";
  public static final String ENCRYPTION_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

  public static final String JWT_KEY = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";

  private final MockMvc mvc;
  private final JsonMapper json;

  Api(MockMvc mvc, JsonMapper json) {
    this.mvc = mvc;
    this.json = json;
  }

  public Response get(String key, String path) {
    return send(HttpMethod.GET, key, path, null);
  }

  public Response post(String key, String path, String body) {
    return send(HttpMethod.POST, key, path, body);
  }

  /** For clients that ask for a response format other than JSON. */
  public Response postAccepting(String accept, String key, String path, String body) {
    return send(HttpMethod.POST, key, path, body, Map.of(HttpHeaders.ACCEPT, accept));
  }

  public Response postEvent(String key, String idempotencyKey, String body) {
    return send(
        HttpMethod.POST, key, "/v1/events", body, Map.of("Idempotency-Key", idempotencyKey));
  }

  public Response patch(String key, String path, String body) {
    return send(HttpMethod.PATCH, key, path, body);
  }

  public Response delete(String key, String path) {
    return send(HttpMethod.DELETE, key, path, null);
  }

  /** What the admin API accepts. The admin key itself only works for getting this. */
  public String adminToken() {
    Response response = post(ADMIN_KEY, "/admin/token", null);
    assertThat(response.status()).as(response.text()).isEqualTo(200);
    return response.string("/token");
  }

  /** Without a body, for tests that only care about access. */
  public Response call(HttpMethod method, String key, String path) {
    return send(method, key, path, null);
  }

  public Tenant createTenant() {
    Response response = post(adminToken(), "/admin/tenants", "{\"name\": \"Acme\"}");
    assertThat(response.status()).as(response.text()).isEqualTo(201);
    return new Tenant(
        UUID.fromString(response.string("/tenant/id")),
        response.string("/apiKey/id"),
        response.string("/apiKey/key"));
  }

  private Response send(HttpMethod method, String key, String path, String body) {
    return send(method, key, path, body, Map.of());
  }

  private Response send(
      HttpMethod method, String key, String path, String body, Map<String, String> headers) {
    var request = MockMvcRequestBuilders.request(method, path);
    headers.forEach(request::header);
    if (key != null) {
      request.header(HttpHeaders.AUTHORIZATION, "Bearer " + key);
    }
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    try {
      MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
      String text = response.getContentAsString();
      return new Response(
          response.getStatus(), text, text.startsWith("{") ? json.readTree(text) : null, response);
    } catch (Exception e) {
      throw new AssertionError(method + " " + path + " threw instead of responding", e);
    }
  }

  public record Tenant(UUID id, String keyId, String key) {}

  public record Response(int status, String text, JsonNode body, MockHttpServletResponse raw) {

    /** The value at a JSON pointer such as {@code /items/0/id}. */
    public String string(String pointer) {
      assertThat(body).as("response body").isNotNull();
      return body.at(pointer).asString();
    }

    public int size(String pointer) {
      assertThat(body).as("response body").isNotNull();
      return body.at(pointer).size();
    }
  }
}
