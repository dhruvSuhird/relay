package dev.relay.endpoint;

/** A saved endpoint together with its signing secret, which can't be shown again. */
record EndpointWithSecret(Endpoint endpoint, String signingSecret) {

  @Override
  public String toString() {
    return "EndpointWithSecret[id=" + endpoint.getId() + "]";
  }
}
