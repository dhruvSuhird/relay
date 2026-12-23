package dev.relay.common.messaging;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Sends several messages at once and waits until Kafka has confirmed or refused each one. */
@Component
public class BatchSender {

  public static final int BATCH_SIZE = 100;

  private final KafkaTemplate<String, String> kafka;
  private final JsonMapper json;

  public BatchSender(KafkaTemplate<String, String> kafka, JsonMapper json) {
    this.kafka = kafka;
    this.json = json;
  }

  /**
   * @param key messages with the same key stay in order
   * @param message what to send for an item; it is written as JSON
   */
  public <T> BatchResult<T> send(
      String topic, List<T> items, Function<T, UUID> key, Function<T, ?> message) {
    Exception failure = null;
    Set<UUID> failedKeys = new HashSet<>();
    List<PendingSend<T>> sends = new ArrayList<>();
    for (T item : items) {
      UUID itemKey = key.apply(item);
      String text = json.writeValueAsString(message.apply(item));
      try {
        sends.add(new PendingSend<>(item, itemKey, kafka.send(topic, itemKey.toString(), text)));
      } catch (KafkaException e) {
        // With Kafka unreachable, each send blocks before failing, so don't try the others.
        failure = e;
        failedKeys.add(itemKey);
        break;
      }
    }
    List<T> confirmed = new ArrayList<>();
    for (PendingSend<T> send : sends) {
      try {
        // Always ends: the producer's delivery.timeout.ms fails sends that take too long.
        send.result().get();
        confirmed.add(send.item());
      } catch (ExecutionException e) {
        failure = e;
        failedKeys.add(send.key());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        failure = e;
        break;
      }
    }
    return new BatchResult<>(confirmed, failedKeys, failure);
  }

  private record PendingSend<T>(T item, UUID key, CompletableFuture<?> result) {}
}
