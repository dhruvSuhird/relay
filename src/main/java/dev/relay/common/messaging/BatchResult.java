package dev.relay.common.messaging;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * @param confirmed what Kafka has confirmed, and nothing else
 * @param failedKeys the keys of the messages that still have to be sent
 * @param failure the last error, or null
 */
public record BatchResult<T>(List<T> confirmed, Set<UUID> failedKeys, Exception failure) {

  boolean mayHaveMore() {
    return failure != null || confirmed.size() == BatchSender.BATCH_SIZE;
  }
}
