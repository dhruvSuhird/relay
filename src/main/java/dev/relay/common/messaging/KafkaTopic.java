package dev.relay.common.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Creates a topic when Kafka is first reachable, and again if it disappears. Spring normally does
 * this once at startup, and would never retry if Kafka was down at that moment.
 */
public class KafkaTopic {

  private final KafkaAdmin admin;
  private final NewTopic topic;
  private volatile boolean exists;

  KafkaTopic(KafkaAdmin admin, String name, int partitions, int replicas) {
    this.admin = admin;
    this.topic = describe(name, partitions, replicas);
  }

  static NewTopic describe(String name, int partitions, int replicas) {
    // Kafka's default of 1 would let a broker confirm a message that no other broker has yet.
    int minInSync = Math.max(1, replicas - 1);
    return TopicBuilder.name(name)
        .partitions(partitions)
        .replicas(replicas)
        .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, String.valueOf(minInSync))
        .build();
  }

  /** Throws when Kafka can't be reached. */
  public void ensureExists() {
    if (!exists) {
      admin.createOrModifyTopics(topic);
      exists = true;
    }
  }

  /** The next {@link #ensureExists} asks Kafka again instead of trusting what was true before. */
  public void forget() {
    exists = false;
  }

  public void recheck() {
    forget();
    ensureExists();
  }
}
