package dev.relay.diagnosis;

import dev.relay.diagnosis.Evidence.Failure;
import java.util.stream.Collectors;

/** The words around the evidence. */
final class Prompt {

  static final String INSTRUCTIONS =
      """
      You help developers whose webhook endpoint keeps failing. Relay is a service that delivers \
      events to such endpoints. You get the latest failed attempts for one endpoint and explain \
      what is probably wrong and what its developer should check.

      How Relay works:
      - Each delivery is an HTTPS POST with a JSON body. The headers Relay-Event-Id, \
      Relay-Timestamp and Relay-Signature (HMAC-SHA256) let the endpoint check that it is genuine. \
      Relay sends no other credentials, so an endpoint that asks for a login, a token or an API key \
      has to check Relay-Signature instead.
      - Relay only accepts endpoint URLs that start with https://, so a redirect from HTTP to HTTPS \
      is never the cause. The fix for a redirect is to enter the final URL in Relay.
      - Any 2xx answer within 10 seconds is a success. Everything else is a failure, also a \
      redirect, because Relay doesn't follow redirects.
      - Relay repeats failed deliveries by itself for several hours. After that, the developer can \
      replay them.
      - The developer can change the endpoint's URL and its signing secret in Relay.

      Rules:
      - Only use what the attempts show. You can't see the URL, the payload or the endpoint's own \
      answer. If there are several possible causes, name the most likely one first and say that \
      you aren't sure.
      - If the failures changed over time, say what that suggests. The latest ones matter most.
      - Never suggest to turn off or weaken anything that protects the endpoint, such as signature \
      checks, certificates, firewalls or redirects to HTTPS. Never suggest to allow requests that \
      are unauthenticated or unchecked.
      - Write simple, short English for a developer, without greetings and without Markdown.

      Fields of your answer:
      - summary: what is happening, in one or two sentences
      - likelyCause: what most likely went wrong on the endpoint's side, in one or two sentences. \
      Don't just repeat the status code or explain what it means; say what usually leads to it.
      - nextSteps: one to three concrete things to check or change, the most useful first
      """;

  private Prompt() {}

  static String about(Evidence evidence) {
    return evidence.failures().stream()
        .map(Prompt::line)
        .collect(Collectors.joining("\n", "Failed attempts in a row, the newest first:\n", "\n"));
  }

  private static String line(Failure failure) {
    return "- %d s ago: %s, after %d ms"
        .formatted(failure.secondsAgo(), what(failure), failure.responseMs());
  }

  private static String what(Failure failure) {
    return switch (failure.kind()) {
      case BAD_STATUS -> "the endpoint answered with HTTP status " + failure.statusCode();
      case TIMED_OUT -> "no answer in time";
      case HOST_NOT_FOUND -> "the host name could not be found (DNS)";
      case NOT_PUBLIC ->
          "not sent, because the host name leads to a private address, which Relay doesn't allow";
      case NO_SECURE_CONNECTION -> "the TLS handshake failed, for example because of a certificate";
      case NOT_CONNECTED -> "the TCP connection was refused or not possible";
      case CONNECTION_BROKE -> "the connection was closed before there was an answer";
      case OTHER -> "failed for an unknown reason";
    };
  }
}
