package dev.relay.fanout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.relay.common.messaging.MessageReader;
import dev.relay.common.messaging.Topics;
import dev.relay.delivery.DeliveryQueue;
import dev.relay.endpoint.EndpointDirectory;
import dev.relay.ingest.EventMessage;
import dev.relay.support.CapturedLogs;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.dao.TransientDataAccessResourceException;

class FanoutListenerTest {

  @RegisterExtension CapturedLogs logs = new CapturedLogs();

  /** Otherwise nobody would find out why Relay has become slow. */
  @Test
  void saysSoWhenEventsOnlyWorkOneByOne() {
    DeliveryQueue queue = mock();
    doThrow(new TransientDataAccessResourceException("too big"))
        .when(queue)
        .enqueue(argThat(events -> events.size() > 1));
    MessageReader messages = mock();
    var records = Stream.generate(FanoutListenerTest::record).limit(3).toList();
    records.forEach(r ->
        org.mockito.Mockito.when(messages.read(r.value(), EventMessage.class))
            .thenReturn(
                new EventMessage(
                    UUID.fromString(r.value()),
                    UUID.randomUUID(),
                    "order.created",
                    Instant.now())));

    new FanoutListener(mock(EndpointDirectory.class), queue, messages).onEvents(records);

    verify(queue, org.mockito.Mockito.times(4)).enqueue(anyList());
    assertThat(logs.lines())
        .singleElement()
        .satisfies(line -> assertThat(line.text()).contains("each worked alone"));
  }

  private static ConsumerRecord<String, String> record() {
    return new ConsumerRecord<>(Topics.EVENTS, 0, 0, "key", UUID.randomUUID().toString());
  }
}
