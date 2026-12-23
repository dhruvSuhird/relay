package dev.relay.endpoint;

/**
 * Where to send a delivery and the secret to sign it with.
 *
 * @param failing whether earlier deliveries kept failing
 */
public record DeliveryTarget(String url, String signingSecret, boolean failing) {

  @Override
  public String toString() {
    return "DeliveryTarget[url=" + url + "]";
  }
}
