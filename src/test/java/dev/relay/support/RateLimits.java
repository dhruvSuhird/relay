package dev.relay.support;

import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.RedisClient;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/** Puts rate limits into the state that a test needs. */
@TestComponent
public class RateLimits {

  private final LettuceConnectionFactory connections;

  RateLimits(LettuceConnectionFactory connections) {
    this.connections = connections;
  }

  /**
   * Refuses the tenant's deliveries for the next 0.3 seconds. An empty bucket isn't enough for
   * that: it gets a new token every 10 ms, so a slow test would find one.
   */
  public void blockDeliveries(Api.Tenant tenant) {
    var client = (RedisClient) connections.getRequiredNativeClient();
    try (var connection =
        client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE))) {
      var bucket =
          Bucket4jLettuce.casBasedBuilder(connection)
              .build()
              .getProxy(
                  "relay:deliveries:" + tenant.id(),
                  () -> {
                    throw new IllegalStateException("The tenant has no bucket yet");
                  });
      long left = bucket.getAvailableTokens();
      bucket.consumeIgnoringRateLimits(left + 30);
    }
  }
}
