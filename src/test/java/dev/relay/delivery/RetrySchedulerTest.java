package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class RetrySchedulerTest {

  private static final String WARNING = "Can't look for lost deliveries";

  private final DeliveryStore deliveries = mock();
  private final RetryScheduler scheduler =
      new RetryScheduler(mock(), mock(), mock(), deliveries, mock());

  /** The search runs every second, so an outage would otherwise fill the log. */
  @Test
  void warnsOncePerDatabaseOutage(CapturedOutput output) {
    when(deliveries.recoverLost(anyInt()))
        .thenThrow(new IllegalStateException("The database is down"))
        .thenThrow(new IllegalStateException("The database is down"))
        .thenReturn(List.of())
        .thenThrow(new IllegalStateException("The database is down again"));

    scheduler.recoverLostDeliveries();
    scheduler.recoverLostDeliveries();
    assertThat(output.getAll()).containsOnlyOnce(WARNING);

    scheduler.recoverLostDeliveries();
    scheduler.recoverLostDeliveries();

    verify(deliveries, times(4)).recoverLost(anyInt());
    assertThat(output.getAll().split(WARNING, -1)).hasSize(3);
  }
}
