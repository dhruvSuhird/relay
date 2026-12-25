package dev.relay.support;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.util.List;
import java.util.Map;
import org.springframework.boot.test.context.TestComponent;
import tools.jackson.databind.json.JsonMapper;

/** Plays Google's API, so that no test needs a key or leaves this machine. */
@TestComponent
public class Gemini implements AutoCloseable {

  public static final String KEY = "test-gemini-key-0123456789";

  public static final String GOOD_ANSWER =
      """
      {"summary": "The endpoint answers every delivery with 503.",
       "likelyCause": "The service behind it is down or overloaded.",
       "nextSteps": ["Check whether the service is running.", "Look at its logs."]}
      """;

  private final WireMockServer google = new WireMockServer(wireMockConfig().dynamicPort());

  Gemini() {
    google.start();
  }

  public String url() {
    return google.baseUrl();
  }

  /** Forgets earlier requests too. */
  public void answers(String text) {
    respond(aResponse().withStatus(200).withBody(body(text)));
  }

  public void answersAfter(int millis, String text) {
    respond(aResponse().withStatus(200).withBody(body(text)).withFixedDelay(millis));
  }

  /** Sends its answer in small parts, so that there is always something to read. */
  public void trickles(int millis, String text) {
    respond(aResponse().withStatus(200).withBody(body(text)).withChunkedDribbleDelay(20, millis));
  }

  public void failsWith(int status) {
    respond(
        aResponse()
            .withStatus(status)
            .withBody(
                """
                {"error": {"code": %d, "message": "details from Google", "status": "FAILED"}}
                """
                    .formatted(status)));
  }

  private void respond(ResponseDefinitionBuilder response) {
    google.resetAll();
    google.stubFor(
        any(anyUrl()).willReturn(response.withHeader("Content-Type", "application/json")));
  }

  private static String body(String text) {
    return JsonMapper.shared()
        .writeValueAsString(
            Map.of(
                "candidates",
                List.of(
                    Map.of(
                        "content",
                        Map.of("role", "model", "parts", List.of(Map.of("text", text))),
                        "finishReason",
                        "STOP",
                        "index",
                        0)),
                "usageMetadata",
                Map.of("promptTokenCount", 1, "candidatesTokenCount", 1, "totalTokenCount", 2)));
  }

  public List<LoggedRequest> requests() {
    return google.getAllServeEvents().stream().map(event -> event.getRequest()).toList();
  }

  @Override
  public void close() {
    google.stop();
  }
}
