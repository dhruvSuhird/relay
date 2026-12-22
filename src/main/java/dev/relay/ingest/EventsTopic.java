package dev.relay.ingest;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

/**
 * Creates the events topic when Kafka is first reachable, and again if it disappears. Spring
 * normally does this once at startup, and would never retry if Kafka was down at that moment.
 */
@Component
class EventsTopic {

  private final KafkaAdmin admin;
  private final NewTopic topic;
  private volatile boolean exists;

  EventsTopic(
      KafkaAdmin admin,
      @Value("${relay.kafka.partitions}") int partitions,
      @Value("${relay.kafka.replicas}") int replicas) {
    this.admin = admin;
    this.topic = describe(partitions, replicas);
  }

  static NewTopic describe(int partitions, int replicas) {
    // Kafka's default of 1 would let a broker confirm an event that no other broker has yet.
    int minInSync = Math.max(1, replicas - 1);
    return TopicBuilder.name(EventMessage.TOPIC)
        .partitions(partitions)
        .replicas(replicas)
        .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, String.valueOf(minInSync))
        .build();
  }

  /** Throws when Kafka can't be reached. */
  void ensureExists() {
    if (!exists) {
      admin.createOrModifyTopics(topic);
      exists = true;
    }
  }

  /** Asks Kafka again instead of trusting what was true before. */
  void recheck() {
    exists = false;
    ensureExists();
  }
}
