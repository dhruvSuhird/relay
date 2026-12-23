package dev.relay.endpoint;

import java.util.List;

/**
 * Where to send a delivery and what to sign it with.
 *
 * @param signingSecrets the newest first; there are two for a while after a rotation
 * @param failing whether earlier deliveries kept failing
 */
public record DeliveryTarget(String url, List<String> signingSecrets, boolean failing) {

  @Override
  public String toString() {
    return "DeliveryTarget[url=" + url + "]";
  }
}
