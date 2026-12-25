package dev.relay.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.delivery.FailureKind;
import dev.relay.diagnosis.DiagnosisProperties.Limits;
import dev.relay.diagnosis.Evidence.Failure;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks the real model about typical problems and writes its answers to a file, for a person to
 * read. Run it with scripts/check-diagnoses.sh after changing the model or the prompt. It costs 24
 * requests, so no other command runs it.
 */
@EnabledIfEnvironmentVariable(named = "RELAY_CHECK_DIAGNOSES", matches = "true")
class RealGeminiTest {

  private static final int RUNS = 3;

  /**
   * @param cause what a useful answer mentions; the name of the status alone isn't enough
   */
  private record Case(String name, String cause, Evidence evidence) {}

  private record Result(String name, int run, boolean namesTheCause, long millis, Answer answer) {}

  private static final List<Case> CASES =
      List.of(
          new Case(
              "always 503",
              "down|overload|crash|not running|resource|maintenance|dependenc|backend|database",
              every(FailureKind.BAD_STATUS, 503, 35)),
          new Case(
              "always 401",
              "signature|authenti|credential",
              every(FailureKind.BAD_STATUS, 401, 20)),
          new Case("always 404", "url|path|route", every(FailureKind.BAD_STATUS, 404, 15)),
          new Case("redirect", "redirect", every(FailureKind.BAD_STATUS, 301, 12)),
          new Case(
              "never answers",
              "slow|too long|timeout|time out|timed out|10 seconds|10-second",
              every(FailureKind.TIMED_OUT, null, 10_003)),
          new Case(
              "unknown host", "dns|domain|host ?name", every(FailureKind.HOST_NOT_FOUND, null, 8)),
          new Case("broken TLS", "certificate", every(FailureKind.NO_SECURE_CONNECTION, null, 60)),
          new Case(
              "timeouts, then 503",
              "overload|load|capacity|resource|crash",
              new Evidence(
                  Stream.concat(
                          failures(FailureKind.BAD_STATUS, 503, 25, 0, 4),
                          failures(FailureKind.TIMED_OUT, null, 10_002, 4, 9))
                      .toList())));

  @Test
  void explainsTypicalProblems() throws Exception {
    String model = System.getenv().getOrDefault("RELAY_GEMINI_MODEL", "gemini-3.5-flash-lite");
    var properties =
        new DiagnosisProperties(
            System.getenv("RELAY_GEMINI_API_KEY"),
            model,
            null,
            Duration.ofSeconds(30),
            5,
            20,
            3,
            Duration.ofMinutes(1),
            new Limits(Duration.ofHours(1), 10, 100));
    List<Result> results = new ArrayList<>();
    try (var gemini = new GeminiClient(properties)) {
      for (Case problem : CASES) {
        for (int run = 1; run <= RUNS; run++) {
          long start = System.nanoTime();
          Answer answer = ask(gemini, problem.evidence());
          long millis = Duration.ofNanos(System.nanoTime() - start).toMillis();
          boolean found =
              Pattern.compile(problem.cause(), Pattern.CASE_INSENSITIVE)
                  .matcher(answer.likelyCause())
                  .find();
          results.add(new Result(problem.name(), run, found, millis, answer));
          // The free tier only allows a few requests per minute.
          Thread.sleep(Duration.ofSeconds(4));
        }
      }
    } finally {
      Path file = Path.of("target", "diagnoses-" + model + ".json");
      Files.writeString(
          file,
          JsonMapper.builder()
              .enable(SerializationFeature.INDENT_OUTPUT)
              .build()
              .writeValueAsString(results));
      System.out.println("The answers are in " + file);
    }

    assertThat(results.stream().filter(Result::namesTheCause).count())
        .as("answers that name the cause")
        .isGreaterThanOrEqualTo(22);
  }

  /** Tries three times, as Relay does, because Google is sometimes overloaded. */
  private static Answer ask(GeminiClient gemini, Evidence evidence) throws InterruptedException {
    for (int tries = 1; ; tries++) {
      try {
        return gemini.explain(evidence);
      } catch (NoAnswerException e) {
        System.out.println("Try " + tries + ": " + e.getMessage());
        if (tries == 3) {
          throw e;
        }
        Thread.sleep(Duration.ofSeconds(20));
      }
    }
  }

  private static Evidence every(FailureKind kind, Integer status, long millis) {
    return new Evidence(failures(kind, status, millis, 0, 7).toList());
  }

  /** Spread out like Relay's retries, the newest first. */
  private static Stream<Failure> failures(
      FailureKind kind, Integer status, long millis, int from, int to) {
    return IntStream.range(from, to)
        .mapToObj(i -> new Failure(kind, status, millis + i % 3, 5 + 12L * i * i));
  }
}
