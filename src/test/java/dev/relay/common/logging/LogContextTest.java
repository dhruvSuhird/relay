package dev.relay.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class LogContextTest {

  @BeforeEach
  @AfterEach
  void clear() {
    MDC.clear();
  }

  @Test
  void addsIdsAndTakesThemAwayAgain() {
    UUID event = UUID.randomUUID();
    MDC.put("requestId", "r1");

    try (var ids = LogContext.open().event(event).tenant(null)) {
      assertThat(MDC.get("eventId")).isEqualTo(event.toString());
      assertThat(MDC.get("requestId")).isEqualTo("r1");
      assertThat(MDC.get("tenantId")).isNull();
    }

    assertThat(MDC.getCopyOfContextMap()).containsOnlyKeys("requestId");
  }

  @Test
  void givesBackTheIdThatWasThereBefore() {
    UUID outer = UUID.randomUUID();
    UUID inner = UUID.randomUUID();

    try (var outside = LogContext.open().event(outer)) {
      try (var inside = LogContext.open().event(inner)) {
        assertThat(MDC.get("eventId")).isEqualTo(inner.toString());
      }
      assertThat(MDC.get("eventId")).isEqualTo(outer.toString());
    }

    assertThat(MDC.get("eventId")).isNull();
  }
}
