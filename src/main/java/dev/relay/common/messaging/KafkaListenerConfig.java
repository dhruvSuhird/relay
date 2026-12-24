package dev.relay.common.messaging;

import dev.relay.common.messaging.MessageReader.UnreadableMessageException;
import java.time.Duration;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.config.ContainerCustomizer;
import org.springframework.kafka.config.ContainerPostProcessor;
import org.springframework.kafka.listener.BatchInterceptor;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration(proxyBeanMethods = false)
public class KafkaListenerConfig {

  /** For listeners that take several messages at once. */
  public static final String COMMIT_PER_BATCH = "commitPerBatch";

  private static final Logger log = LoggerFactory.getLogger(KafkaListenerConfig.class);

  /**
   * Keeps retrying a message while Postgres or Kafka is down, because skipping it would lose it. A
   * message that can never work, such as one that isn't valid JSON, is logged and skipped, because
   * retrying it would block everything behind it.
   */
  @Bean
  DefaultErrorHandler kafkaErrorHandler() {
    var backOff = new ExponentialBackOff(1_000, 2);
    backOff.setMaxInterval(10_000);
    var handler =
        new DefaultErrorHandler(
            (message, e) ->
                log.error(
                    "Skipping a message that can't be handled: {}-{} at offset {}",
                    message.topic(),
                    message.partition(),
                    message.offset(),
                    e),
            backOff);
    handler.addNotRetryableExceptions(
        UnreadableMessageException.class, DataIntegrityViolationException.class);
    handler.setRetryListeners((message, e, attempt) -> {
      if (attempt == 1) {
        log.warn(
            "Handling a message failed; it is retried if it can still work: {}-{} at offset {}",
            message.topic(),
            message.partition(),
            message.offset(),
            e);
      }
    });
    // The listener above explains the problem once; Spring would repeat it for every retry.
    handler.setLogLevel(KafkaException.Level.DEBUG);
    return handler;
  }

  /**
   * Listeners attach IDs to the log lines of a message, and the error handler above still needs
   * them after the listener has failed. So they are removed here, when both are done.
   */
  @Bean
  RecordInterceptor<Object, Object> logContextPerMessage() {
    return new RecordInterceptor<>() {
      @Override
      public ConsumerRecord<Object, Object> intercept(
          ConsumerRecord<Object, Object> message, Consumer<Object, Object> consumer) {
        return message;
      }

      @Override
      public void afterRecord(
          ConsumerRecord<Object, Object> message, Consumer<Object, Object> consumer) {
        MDC.clear();
      }
    };
  }

  /** The same for listeners that take several messages at once: before each batch. */
  @Bean
  BatchInterceptor<Object, Object> logContextPerBatch() {
    return (batch, consumer) -> {
      MDC.clear();
      return batch;
    };
  }

  /** The default setting, one commit per message, doesn't work with batches. */
  @Bean(COMMIT_PER_BATCH)
  ContainerPostProcessor<Object, Object, ConcurrentMessageListenerContainer<Object, Object>>
      commitPerBatch() {
    return container -> container.getContainerProperties().setAckMode(AckMode.BATCH);
  }

  /** Long enough to finish one slow delivery before the app stops. */
  @Bean
  ContainerCustomizer<Object, Object, ConcurrentMessageListenerContainer<Object, Object>>
      kafkaShutdownTimeout() {
    return container ->
        container.getContainerProperties().setShutdownTimeout(Duration.ofSeconds(15).toMillis());
  }
}
