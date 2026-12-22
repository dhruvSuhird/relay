package dev.relay.common.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UuidV7Test {

  @Test
  void putsTheTimestampInTheFirst48Bits() {
    UUID id = UuidV7.at(Instant.ofEpochMilli(0x0123456789ABL));

    assertThat(id.toString()).startsWith("01234567-89ab-7");
    assertThat(id.version()).isEqualTo(7);
    assertThat(id.variant()).isEqualTo(2);
  }

  @Test
  void twoIdsInTheSameMillisecondDiffer() {
    Instant now = Instant.ofEpochMilli(1_800_000_000_000L);

    assertThat(UuidV7.at(now)).isNotEqualTo(UuidV7.at(now));
  }
}
