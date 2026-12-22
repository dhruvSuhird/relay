package dev.relay.ingest;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

/**
 * Creates the events topic the first time Kafka is reachable. Spring normally does this once at
 * startup, and would never retry if Kafka was down at that moment.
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
    this.topic =
        TopicBuilder.name(EventMessage.TOPIC).partitions(partitions).replicas(replicas).build();
  }

  void ensureExists() {
    if (!exists) {
      admin.createOrModifyTopics(topic);
      exists = true;
    }
  }
}
