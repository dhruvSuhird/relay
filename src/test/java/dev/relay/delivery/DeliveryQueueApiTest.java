package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.relay.common.messaging.KafkaTopic;
import dev.relay.common.messaging.Topics;
import dev.relay.support.Api;
import dev.relay.support.ApiTest;
import dev.relay.support.Messages;
import dev.relay.support.Subscribers;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

@ApiTest
class DeliveryQueueApiTest {

  @Autowired Api api;
  @Autowired Subscribers subscribers;
  @Autowired Messages messages;
  @Autowired DeliveryQueue queue;
  @Autowired DeliveryRepository repository;
  @Autowired JsonMapper json;
  @Autowired Clock clock;

  /** The listener repeats the event after an error, and that must not create a second delivery. */
  @Test
  void whatKafkaDidNotConfirmIsQueuedByTheNextTry() {
    var tenant = api.createTenant();
    var endpoint = subscribers.register(tenant, "http://localhost:1/hooks", "order.created");
    var event =
        api.postEvent(tenant.key(), "order-1", "{\"type\": \"order.created\", \"payload\": {}}");
    UUID eventId = UUID.fromString(event.string("/id"));
    var targets = List.of(new DeliveryQueue.Targets(tenant.id(), eventId, List.of(endpoint.id())));
    KafkaTemplate<String, String> brokenKafka = mock();
    when(brokenKafka.send(anyString(), anyString(), anyString()))
        .thenReturn(CompletableFuture.failedFuture(new TimeoutException("No answer")));
    KafkaTopic topic = mock();
    var broken = new DeliveryQueue(repository, topic, brokenKafka, json, clock);

    assertThatThrownBy(() -> broken.enqueue(targets))
        .hasRootCauseInstanceOf(TimeoutException.class);
    // The topic may have been deleted, so it has to be checked again.
    verify(topic).forget();
    assertThat(messages.withKey(Topics.DELIVERIES, endpoint.id())).isEmpty();

    queue.enqueue(targets);

    assertThat(messages.withKey(Topics.DELIVERIES, endpoint.id())).hasSize(1);
    assertThat(api.get(tenant.key(), "/v1/deliveries").size("/items")).isEqualTo(1);
  }
}
