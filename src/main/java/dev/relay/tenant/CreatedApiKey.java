package dev.relay.tenant;

/** A saved key together with its plaintext, which can't be shown again. */
record CreatedApiKey(ApiKey apiKey, String plaintext) {

  @Override
  public String toString() {
    return "CreatedApiKey[prefix=" + apiKey.getPrefix() + "]";
  }
}
