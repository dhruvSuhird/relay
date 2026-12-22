package dev.relay.endpoint;

/** A saved endpoint together with its signing secret, which can't be shown again. */
record CreatedEndpoint(Endpoint endpoint, String signingSecret) {

  @Override
  public String toString() {
    return "CreatedEndpoint[id=" + endpoint.getId() + "]";
  }
}
