package dev.relay;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FailsOnPurposeTest {

  @Test
  void mustKeepThisPullRequestFromBeingMerged() {
    assertThat(1 + 1).isEqualTo(3);
  }
}
