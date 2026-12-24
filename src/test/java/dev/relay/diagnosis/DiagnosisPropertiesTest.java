package dev.relay.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.relay.diagnosis.DiagnosisProperties.Limits;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DiagnosisPropertiesTest {

  private static final Limits LIMITS = new Limits(Duration.ofHours(1), 10, 100);

  @Test
  void neverPrintsTheKey() {
    assertThat(properties("secret-key", 5, 20, 3, 30, 60).toString())
        .doesNotContain("secret-key")
        .contains("some-model");
  }

  @Test
  void refusesSettingsThatCannotWork() {
    assertThatThrownBy(() -> properties("k", 0, 20, 3, 30, 60)).hasMessageContaining("failures");
    assertThatThrownBy(() -> properties("k", 5, 4, 3, 30, 60)).hasMessageContaining("failures");
    assertThatThrownBy(() -> properties("k", 5, 20, 0, 30, 60)).hasMessageContaining("max-tries");
    assertThatThrownBy(() -> properties("k", 5, 20, 3, 0, 60)).hasMessageContaining("timeout");
    // Otherwise a second instance would ask while the first one is still waiting.
    assertThatThrownBy(() -> properties("k", 5, 20, 3, 30, 30)).hasMessageContaining("first-pause");
  }

  @Test
  void withoutAKeyNothingIsEverAsked() {
    var runner = new ApplicationContextRunner().withUserConfiguration(OnlyWithAKey.class);

    runner.run(context -> assertThat(context).doesNotHaveBean(Marker.class));
    runner
        .withPropertyValues("relay.diagnosis.api-key=  ")
        .run(context -> assertThat(context).doesNotHaveBean(Marker.class));
    runner
        .withPropertyValues("relay.diagnosis.api-key=some-key")
        .run(context -> assertThat(context).hasSingleBean(Marker.class));
  }

  record Marker() {}

  @KeyIsSet
  static class OnlyWithAKey {

    @org.springframework.context.annotation.Bean
    Marker marker() {
      return new Marker();
    }
  }

  private static DiagnosisProperties properties(
      String key, int inARow, int sent, int tries, int timeoutSeconds, int pauseSeconds) {
    return new DiagnosisProperties(
        key,
        "some-model",
        null,
        Duration.ofSeconds(timeoutSeconds),
        inARow,
        sent,
        tries,
        Duration.ofSeconds(pauseSeconds),
        LIMITS);
  }
}
