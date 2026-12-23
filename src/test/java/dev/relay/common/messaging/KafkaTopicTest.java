package dev.relay.common.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class KafkaTopicTest {

  /** With 3 copies, a confirmed event must be on 2 brokers, so losing one can't lose the event. */
  @ParameterizedTest
  @CsvSource({"1, 1", "2, 1", "3, 2"})
  void requiresAllCopiesButOneToConfirm(int replicas, String minInSync) {
    var topic = KafkaTopic.describe("any", 3, replicas);

    assertThat(topic.replicationFactor()).isEqualTo((short) replicas);
    assertThat(topic.configs()).containsEntry("min.insync.replicas", minInSync);
  }
}
