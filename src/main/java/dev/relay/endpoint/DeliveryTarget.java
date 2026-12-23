package dev.relay.endpoint;

/** Where to send a delivery and the secret to sign it with. */
public record DeliveryTarget(String url, String signingSecret) {

  @Override
  public String toString() {
    return "DeliveryTarget[url=" + url + "]";
  }
}
