package dev.relay.support;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.kafka.core.ConsumerFactory;

/** Reads what Relay has sent to Kafka. */
@TestComponent
public class Messages {

  private final ConsumerFactory<String, String> consumers;

  Messages(ConsumerFactory<String, String> consumers) {
    this.consumers = consumers;
  }

  /** Reads the whole topic and keeps the messages with this key, oldest first. */
  public List<ConsumerRecord<String, String>> withKey(String topic, UUID key) {
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
    try (var consumer = consumers.createConsumer("test-" + UUID.randomUUID(), "")) {
      var partitions =
          consumer.partitionsFor(topic).stream()
              .map(p -> new TopicPartition(p.topic(), p.partition()))
              .toList();
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      var ends = consumer.endOffsets(partitions);
      while (partitions.stream().anyMatch(p -> consumer.position(p) < ends.get(p))) {
        for (var message : consumer.poll(Duration.ofMillis(200))) {
          if (key.toString().equals(message.key())) {
            found.add(message);
          }
        }
      }
    }
    return found;
  }
}
