package dev.relay.delivery;

import dev.relay.delivery.PublicAddressResolver.BlockedAddressException;
import io.netty.channel.ChannelOption;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;
import org.reactivestreams.Subscription;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;
import reactor.netty.resources.LoopResources;

/** Makes one HTTP attempt. Every outcome is returned as a result; nothing is thrown. */
class WebhookSender implements AutoCloseable {

  private final Duration totalTimeout;
  private final PublicAddressResolver publicAddresses = new PublicAddressResolver();
  private final LoopResources threads = LoopResources.create("webhook", 2, true);
  private final WebClient client;

  WebhookSender(boolean allowPrivateAddresses, Duration connectTimeout, Duration totalTimeout) {
    this.totalTimeout = totalTimeout;
    // A new connection each time: reusing one that the subscriber has just closed would look like a
    // failed delivery. The cost is a TLS handshake per attempt.
    HttpClient http =
        HttpClient.create(ConnectionProvider.newConnection())
            .runOn(threads, false)
            .followRedirect(false)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) connectTimeout.toMillis());
    if (!allowPrivateAddresses) {
      http = http.resolver(publicAddresses);
    }
    this.client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(http)).build();
  }

  SendResult send(String url, Map<String, String> headers, byte[] body) {
    long start = System.nanoTime();
    Integer status = null;
    String error;
    try {
      status =
          client
              .post()
              .uri(URI.create(url))
              .headers(all -> headers.forEach(all::set))
              .bodyValue(body)
              .exchangeToMono(WebhookSender::statusOnly)
              // Covers the whole attempt, so headers that trickle in can't keep it going.
              .timeout(totalTimeout, Mono.error(new TimeoutException()))
              .block();
      error = status / 100 == 2 ? null : "The endpoint answered " + status;
    } catch (RuntimeException e) {
      error = describe(e);
    }
    return new SendResult(status, error, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
  }

  /**
   * Only the status decides, so the connection is closed without reading the body. The body has to
   * be subscribed to and cancelled: if it is left alone, Spring reads it to the end.
   */
  private static Mono<Integer> statusOnly(ClientResponse response) {
    response
        .bodyToFlux(DataBuffer.class)
        .subscribe(
            new BaseSubscriber<>() {
              @Override
              protected void hookOnSubscribe(Subscription body) {
                cancel();
              }
            });
    return Mono.just(response.statusCode().value());
  }

  /** Short and fixed texts, because tenants see them and an AI will read them later. */
  private static String describe(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      switch (cause) {
        case BlockedAddressException blocked -> {
          return blocked.getMessage();
        }
        case TimeoutException timeout -> {
          return "Timed out waiting for the endpoint";
        }
        case UnknownHostException unknown -> {
          return "The endpoint's host name could not be found";
        }
        case SSLException ssl -> {
          return "No secure connection (TLS) could be made to the endpoint";
        }
        case ConnectException refused -> {
          return "Could not connect to the endpoint";
        }
        default -> {
          // Keep looking: the useful cause is usually wrapped.
        }
      }
    }
    return "The connection to the endpoint broke";
  }

  @Override
  public void close() {
    publicAddresses.close();
    threads.dispose();
  }
}
