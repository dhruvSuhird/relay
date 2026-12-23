package dev.relay.common.messaging;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

@Configuration(proxyBeanMethods = false)
class KafkaTopicsConfig {

  private final KafkaAdmin admin;
  private final int replicas;

  KafkaTopicsConfig(KafkaAdmin admin, @Value("${relay.kafka.replicas}") int replicas) {
    this.admin = admin;
    this.replicas = replicas;
  }

  @Bean
  KafkaTopic eventsTopic(@Value("${relay.kafka.events-partitions}") int partitions) {
    return new KafkaTopic(admin, Topics.EVENTS, partitions, replicas);
  }

  @Bean
  KafkaTopic deliveriesTopic(@Value("${relay.kafka.deliveries-partitions}") int partitions) {
    return new KafkaTopic(admin, Topics.DELIVERIES, partitions, replicas);
  }

  @Bean
  KafkaTopic deadLetterTopic(@Value("${relay.kafka.dead-letter-partitions}") int partitions) {
    return new KafkaTopic(admin, Topics.DEAD_LETTER, partitions, replicas);
  }
}
