package dev.relay.ratelimit;

import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.distributed.proxy.optimization.Optimizations;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.RedisClient;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.ConcurrentReferenceHashMap;

/**
 * Token buckets in Redis, so that all instances count together.
 *
 * <p>When Redis fails, there is no answer instead of an error, and Redis is left alone for a
 * second. Otherwise every request would wait for the timeout during the whole outage.
 */
@Component
class TokenBuckets {

  private static final Logger log = LoggerFactory.getLogger(TokenBuckets.class);
  private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(1);

  private final LettuceConnectionFactory connections;
  private final AtomicBoolean failing = new AtomicBoolean();
  private final AtomicLong resumeAt = new AtomicLong(System.nanoTime());
  private volatile ProxyManager<String> buckets;

  /** Only a cache: memory can be freed at any time, and then the bucket is opened again. */
  private final Map<String, BucketProxy> shared = new ConcurrentReferenceHashMap<>();

  TokenBuckets(LettuceConnectionFactory connections) {
    this.connections = connections;
  }

  /** Takes one token if there is one. Empty when Redis can't tell. */
  Optional<ConsumptionProbe> take(String bucket, BucketConfiguration limit) {
    long resume = resumeAt.get();
    if (System.nanoTime() - resume < 0) {
      return Optional.empty();
    }
    try {
      if (buckets == null && !connect(resume)) {
        return Optional.empty();
      }
      ConsumptionProbe result =
          shared.computeIfAbsent(bucket, key -> open(key, limit)).tryConsumeAndReturnRemaining(1);
      if (failing.compareAndSet(true, false)) {
        log.info("Redis works again, so rate limits apply again");
      }
      return Optional.of(result);
    } catch (RuntimeException e) {
      resumeAt.set(System.nanoTime() + PAUSE_AFTER_FAILURE.toNanos());
      if (failing.compareAndSet(false, true)) {
        log.warn("Can't reach Redis; everything is allowed until this works", e);
      }
      return Optional.empty();
    }
  }

  /**
   * An update is lost and repeated when another one was faster. With many requests at once, the
   * repeats used up the timeout, which looked like an outage and switched the limit off. So all
   * threads share one object per bucket, and those that wait are sent to Redis together.
   */
  private BucketProxy open(String bucket, BucketConfiguration limit) {
    return buckets.builder().withOptimization(Optimizations.batching()).build(bucket, () -> limit);
  }

  /**
   * Connects on first use, so the app can start without Redis. After that, the client reconnects by
   * itself.
   *
   * @return false if another thread is already trying
   */
  private boolean connect(long resume) {
    if (!resumeAt.compareAndSet(resume, System.nanoTime() + PAUSE_AFTER_FAILURE.toNanos())) {
      return false;
    }
    var client = (RedisClient) connections.getRequiredNativeClient();
    buckets =
        Bucket4jLettuce.casBasedBuilder(
                client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE)))
            .requestTimeout(connections.getClientConfiguration().getCommandTimeout())
            // A full bucket is the same as none, so Redis may forget it.
            .expirationAfterWrite(
                ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(
                    Duration.ofSeconds(1)))
            .build();
    resumeAt.set(System.nanoTime());
    return true;
  }
}
