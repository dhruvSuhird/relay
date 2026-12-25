package dev.relay.diagnosis;

/** The message is safe to log: it never contains anything that Google sent. */
class NoAnswerException extends RuntimeException {

  NoAnswerException(String message) {
    super(message);
  }
}
