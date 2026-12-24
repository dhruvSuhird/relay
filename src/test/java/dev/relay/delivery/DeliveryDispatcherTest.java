package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class DeliveryDispatcherTest {

  private final DeliveryWorker worker = mock();
  private final DeliveryStore deliveries = mock();
  private final SendingSlots slots = new SendingSlots(1, 1);
  private final DeliveryDispatcher dispatcher =
      new DeliveryDispatcher(worker, deliveries, slots, mock());
  private final DeliveryMessage message =
      new DeliveryMessage(
          UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

  /** Otherwise the tenant would lose a slot for good with every crash. */
  @Test
  void aCrashWhileSendingGivesTheSlotBack() {
    when(worker.prepare(message))
        .thenReturn(
            Optional.of(() -> {
              throw new IllegalStateException("The database is down");
            }));

    dispatcher.dispatch(message);
    dispatcher.close();

    assertThat(slots.tryTake(message.tenantId())).isTrue();
  }

  @Test
  void aCrashBeforeSendingGivesTheSlotBack() {
    when(worker.prepare(message)).thenThrow(new IllegalStateException("The database is down"));

    assertThatThrownBy(() -> dispatcher.dispatch(message))
        .isInstanceOf(IllegalStateException.class);

    assertThat(slots.tryTake(message.tenantId())).isTrue();
    verify(deliveries, never()).postpone(any());
  }

  @Test
  void aShutdownWaitsForWhatIsBeingSent() throws Exception {
    var started = new CountDownLatch(1);
    var answered = new CountDownLatch(1);
    var finished = new AtomicBoolean();
    when(worker.prepare(message))
        .thenReturn(
            Optional.of(() -> {
              started.countDown();
              awaitQuietly(answered);
              finished.set(true);
            }));
    dispatcher.dispatch(message);
    started.await();

    var shutdown = CompletableFuture.runAsync(dispatcher::close);

    Thread.sleep(200);
    assertThat(shutdown).isNotDone();
    answered.countDown();
    shutdown.get(5, TimeUnit.SECONDS);
    assertThat(finished).isTrue();
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
