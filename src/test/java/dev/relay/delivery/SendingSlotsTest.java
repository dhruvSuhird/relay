package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SendingSlotsTest {

  private static final UUID NOISY = UUID.randomUUID();
  private static final UUID QUIET = UUID.randomUUID();

  @Test
  void aTenantCannotTakeMoreThanItsShare() {
    var slots = new SendingSlots(2, 10);

    assertThat(slots.tryTake(NOISY)).isTrue();
    assertThat(slots.tryTake(NOISY)).isTrue();
    assertThat(slots.tryTake(NOISY)).isFalse();

    assertThat(slots.tryTake(QUIET)).isTrue();
  }

  @Test
  void aSlotCanBeUsedAgain() {
    var slots = new SendingSlots(1, 10);
    slots.tryTake(NOISY);
    // A refusal must not use anything up.
    slots.tryTake(NOISY);

    slots.giveBack(NOISY);

    assertThat(slots.tryTake(NOISY)).isTrue();
    assertThat(slots.tryTake(NOISY)).isFalse();
  }

  @Test
  void waitsWhenTheWholeInstanceIsBusy() throws Exception {
    var slots = new SendingSlots(5, 1);
    slots.tryTake(NOISY);

    var waiting = CompletableFuture.supplyAsync(() -> slots.tryTake(QUIET));
    Thread.sleep(200);
    assertThat(waiting).isNotDone();
    slots.giveBack(NOISY);

    assertThat(waiting.get(5, TimeUnit.SECONDS)).isTrue();
  }
}
