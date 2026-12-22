package dev.relay.common.error;

/** A request field broke a rule that annotations can't express. Becomes a 400 response. */
public class InvalidFieldException extends RuntimeException {

  private final String field;

  public InvalidFieldException(String field, String message) {
    super(message);
    this.field = field;
  }

  public String field() {
    return field;
  }
}
