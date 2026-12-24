package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;

class FailureKindTest {

  @Test
  void anAnswerWithAStatusIsABadStatusWhateverTheText() {
    assertThat(FailureKind.of(503, "The endpoint answered 503")).isEqualTo(FailureKind.BAD_STATUS);
  }

  @ParameterizedTest
  @EnumSource(
      mode = Mode.EXCLUDE,
      names = {"BAD_STATUS", "OTHER"})
  void isFoundAgainByTheTextThatWasSaved(FailureKind kind) {
    assertThat(FailureKind.of(null, kind.text())).isEqualTo(kind);
  }

  /** So that no text from anywhere else can get through. */
  @Test
  void anUnknownTextBecomesOther() {
    assertThat(FailureKind.of(null, "https://user:password@example.com is down"))
        .isEqualTo(FailureKind.OTHER);
  }
}
