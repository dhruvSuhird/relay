package dev.relay.diagnosis;

enum DiagnosisStatus {
  WAITING,
  DONE,
  /** Google gave no usable answer. */
  FAILED,
  /** A daily limit was reached, so Google wasn't asked. */
  REFUSED
}
