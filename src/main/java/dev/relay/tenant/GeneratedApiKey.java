package dev.relay.tenant;

/** A new key. The plaintext exists only here and in the response that shows it once. */
record GeneratedApiKey(String plaintext, String prefix, String hash) {

  @Override
  public String toString() {
    return "GeneratedApiKey[prefix=" + prefix + "]";
  }
}
