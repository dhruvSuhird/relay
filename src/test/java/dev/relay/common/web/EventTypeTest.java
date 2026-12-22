package dev.relay.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EventTypeTest {

  record Holder(List<@EventType String> types) {}

  private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

  @ParameterizedTest
  @ValueSource(strings = {"a", "order.created", "order_line.item_2.added"})
  void acceptsDottedLowercaseNames(String type) {
    assertThat(isValid(type)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".", "a.", ".a", "a..b", "Order.created", "a b", "a\n"})
  void rejectsOtherNames(String type) {
    assertThat(isValid(type)).isFalse();
  }

  @Test
  void acceptsUpTo100Characters() {
    assertThat(isValid("a".repeat(100))).isTrue();
    assertThat(isValid("a".repeat(101))).isFalse();
  }

  /** A server thread's stack is small, and a careless pattern recurses once per segment. */
  @Test
  void rejectsAHugeNameWithoutOverflowingTheStack() {
    String huge = "a" + ".a".repeat(100_000);
    var result = new CompletableFuture<Boolean>();

    new Thread(
            null,
            () -> {
              try {
                result.complete(isValid(huge));
              } catch (Throwable e) {
                result.completeExceptionally(e);
              }
            },
            "server-sized-stack",
            1024 * 1024)
        .start();

    assertThat(result.join()).isFalse();
  }

  private boolean isValid(String type) {
    return validator.validate(new Holder(List.of(type))).isEmpty();
  }
}
