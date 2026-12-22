package dev.relay.common.crypto;

/** The stored value is damaged, was moved from another row, or was encrypted with another key. */
public class SecretDecryptionException extends RuntimeException {

  public SecretDecryptionException(String message) {
    super(message);
  }

  public SecretDecryptionException(String message, Throwable cause) {
    super(message, cause);
  }
}
