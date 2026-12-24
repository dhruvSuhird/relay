package dev.relay.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
class ContainersTestConfiguration {

  @Bean
  DynamicPropertyRegistrar geminiUrl(Gemini gemini) {
    return properties -> properties.add("relay.diagnosis.base-url", gemini::url);
  }

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgres() {
    return new PostgreSQLContainer("postgres:16.16-alpine");
  }

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redis() {
    return new GenericContainer<>("redis:8.8.6").withExposedPorts(6379);
  }

  @Bean
  @ServiceConnection
  KafkaContainer kafka() {
    return new KafkaContainer("apache/kafka:4.3.2")
        .withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m")
        .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
  }
}
