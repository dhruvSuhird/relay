package dev.relay.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookSenderTest {

  private static final byte[] BODY = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
  private static final Duration TOTAL_TIMEOUT = Duration.ofMillis(800);

  @RegisterExtension
  static WireMockExtension subscriber =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  private final WebhookSender sender =
      new WebhookSender(true, Duration.ofMillis(500), TOTAL_TIMEOUT);
  private final WebhookSender publicOnly =
      new WebhookSender(false, Duration.ofMillis(500), TOTAL_TIMEOUT);

  @Test
  void postsTheExactBodyAndHeaders() {
    subscriber.stubFor(post(anyUrl()).willReturn(aResponse().withStatus(204)));

    SendResult result = send(url("/hooks?a=%20b"));

    assertThat(result.succeeded()).isTrue();
    assertThat(result.statusCode()).isEqualTo(204);
    subscriber.verify(
        1,
        postRequestedFor(urlEqualTo("/hooks?a=%20b"))
            .withHeader("Relay-Event-Id", equalTo("1"))
            .withHeader("Content-Type", equalTo("application/json"))
            .withRequestBody(equalTo("{\"id\":\"1\"}")));
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 404, 429, 500, 503})
  void anyOtherStatusIsAFailure(int status) {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(status)));

    SendResult result = send(url("/hooks"));

    assertThat(result.succeeded()).isFalse();
    assertThat(result.statusCode()).isEqualTo(status);
    assertThat(result.error()).contains(String.valueOf(status));
  }

  @Test
  void doesNotFollowRedirects() {
    subscriber.stubFor(
        any(urlEqualTo("/hooks"))
            .willReturn(aResponse().withStatus(307).withHeader("Location", url("/elsewhere"))));
    subscriber.stubFor(any(urlEqualTo("/elsewhere")).willReturn(aResponse().withStatus(200)));

    SendResult result = send(url("/hooks"));

    assertThat(result.succeeded()).isFalse();
    assertThat(result.statusCode()).isEqualTo(307);
    subscriber.verify(0, WireMock.anyRequestedFor(urlEqualTo("/elsewhere")));
  }

  @Test
  void givesUpOnASlowSubscriber() {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200).withFixedDelay(3000)));

    SendResult result = send(url("/hooks"));

    assertThat(result.error()).containsIgnoringCase("timed out");
    assertThat(result.latencyMs()).isBetween(500L, 2000L);
  }

  /** Each byte arrives in time, so only a limit on the whole attempt stops this. */
  @Test
  void givesUpOnAResponseThatNeverEnds() {
    subscriber.stubFor(
        any(anyUrl())
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withBody("x".repeat(10_000))
                    .withChunkedDribbleDelay(100, 10_000)));

    SendResult result = send(url("/hooks"));

    assertThat(result.error()).containsIgnoringCase("timed out");
    assertThat(result.latencyMs()).isLessThan(2000L);
  }

  @Test
  void recordsABrokenConnection() {
    subscriber.stubFor(
        any(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

    SendResult result = send(url("/hooks"));

    assertThat(result.succeeded()).isFalse();
    assertThat(result.statusCode()).isNull();
  }

  @Test
  void recordsARefusedConnection() throws IOException {
    int closedPort;
    try (var socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }

    SendResult result = send("http://127.0.0.1:" + closedPort + "/hooks");

    assertThat(result.error()).containsIgnoringCase("connect");
    assertThat(result.statusCode()).isNull();
  }

  @Test
  void recordsAnUnknownHost() {
    SendResult result = send("http://does-not-exist.invalid/hooks");

    assertThat(result.succeeded()).isFalse();
    assertThat(result.statusCode()).isNull();
  }

  /** Plain addresses, a name that resolves to one, and unusual spellings of 127.0.0.1. */
  @ParameterizedTest
  @ValueSource(
      strings = {"127.0.0.1", "[::1]", "[::ffff:127.0.0.1]", "localhost", "127.1", "2130706433"})
  void neverContactsAPrivateAddress(String host) {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));

    SendResult result =
        publicOnly.send("http://" + host + ":" + subscriber.getPort() + "/hooks", Map.of(), BODY);

    assertThat(result.succeeded()).isFalse();
    assertThat(result.statusCode()).isNull();
    subscriber.verify(0, WireMock.anyRequestedFor(anyUrl()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"127.0.0.1", "localhost"})
  void saysWhenTheAddressIsTheProblem(String host) {
    SendResult result = publicOnly.send("http://" + host + ":1/hooks", Map.of(), BODY);

    assertThat(result.error()).contains("not a public address");
  }

  /** Guards the test above: the same names do reach the subscriber when it is allowed. */
  @Test
  void localhostReallyPointsAtTheTestSubscriber() throws Exception {
    subscriber.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));

    assertThat(InetAddress.getByName("localhost").isLoopbackAddress()).isTrue();
    assertThat(send("http://localhost:" + subscriber.getPort() + "/hooks").statusCode())
        .isEqualTo(200);
  }

  private SendResult send(String url) {
    return sender.send(
        url, Map.of("Relay-Event-Id", "1", "Content-Type", "application/json"), BODY);
  }

  private static String url(String path) {
    return "http://127.0.0.1:" + subscriber.getPort() + path;
  }
}
