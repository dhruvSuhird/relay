package dev.relay.delivery;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Starts sending a delivery and returns at once, so that one slow subscriber can't hold up the
 * deliveries behind it in the same Kafka partition.
 *
 * <p>Kafka forgets the message as soon as this returns. By then the delivery is claimed in
 * Postgres. If this instance dies, {@link RetryScheduler} finds the claim.
 */
@Component
class DeliveryDispatcher implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(DeliveryDispatcher.class);

  private final DeliveryWorker worker;
  private final DeliveryStore deliveries;
  private final SendingSlots slots;
  private final ExecutorService threads =
      Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("send-", 0).factory());

  DeliveryDispatcher(DeliveryWorker worker, DeliveryStore deliveries, SendingSlots slots) {
    this.worker = worker;
    this.deliveries = deliveries;
    this.slots = slots;
  }

  void dispatch(DeliveryMessage message) {
    if (!slots.tryTake(message.tenantId())) {
      deliveries.postpone(message.deliveryId());
      return;
    }
    Runnable send = null;
    try {
      send = worker.prepare(message).orElse(null);
    } finally {
      if (send == null) {
        slots.giveBack(message.tenantId());
      }
    }
    if (send != null) {
      start(send, message);
    }
  }

  private void start(Runnable send, DeliveryMessage message) {
    threads.execute(() -> {
      try {
        send.run();
      } catch (RuntimeException e) {
        // Most likely the database is down, so this can't be saved either.
        log.warn("Delivery {} is sent again once its claim expires", message.deliveryId(), e);
      } finally {
        slots.giveBack(message.tenantId());
      }
    });
  }

  /** On shutdown, waits for what is being sent. The timeout of each attempt limits this. */
  @Override
  public void close() {
    threads.close();
  }
}
