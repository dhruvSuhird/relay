package dev.relay.ingest;

import dev.relay.common.error.InvalidFieldException;
import java.math.BigDecimal;
import tools.jackson.databind.JsonNode;

/**
 * Refuses payloads that are valid JSON but that Relay couldn't deliver exactly as they were sent.
 */
final class PayloadPolicy {

  /** Postgres writes 1e100000 out in full, so a few short numbers could grow to gigabytes. */
  private static final int MAX_DIGITS = 400;

  private PayloadPolicy() {}

  /** The recursion is safe because the JSON parser already limits how deep nesting can go. */
  static void check(JsonNode node) {
    if (node.isObject()) {
      node.properties()
          .forEach(field -> {
            checkText(field.getKey());
            check(field.getValue());
          });
    } else if (node.isArray()) {
      node.forEach(PayloadPolicy::check);
    } else if (node.isString()) {
      checkText(node.asString());
    } else if (node.isNumber()) {
      checkNumber(node.decimalValue());
    }
  }

  private static void checkText(String text) {
    // codePoints() joins valid surrogate pairs, so any surrogate still visible is half a character.
    boolean storable = text.codePoints().noneMatch(c -> c == 0 || isSurrogate(c));
    if (!storable) {
      throw new InvalidFieldException(
          "payload", "must not contain NUL characters or incomplete Unicode characters");
    }
  }

  private static boolean isSurrogate(int codePoint) {
    return codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE;
  }

  private static void checkNumber(BigDecimal number) {
    long digitsBeforePoint = (long) number.precision() - number.scale();
    if (digitsBeforePoint > MAX_DIGITS || number.scale() > MAX_DIGITS) {
      throw new InvalidFieldException(
          "payload", "must not contain numbers with over " + MAX_DIGITS + " digits");
    }
  }
}
