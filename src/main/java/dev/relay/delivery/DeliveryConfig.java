package dev.relay.delivery;

import java.util.concurrent.ThreadLocalRandom;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class DeliveryConfig {

  @Bean
  RetryPolicy retryPolicy(DeliveryProperties properties) {
    return new RetryPolicy(properties.retry(), () -> ThreadLocalRandom.current().nextDouble());
  }

  @Bean
  EndpointBreakers endpointBreakers(DeliveryProperties properties) {
    return new EndpointBreakers(properties.breaker());
  }

  @Bean
  SendingSlots sendingSlots(DeliveryProperties properties) {
    return new SendingSlots(properties.concurrency().perTenant(), properties.concurrency().total());
  }

  @Bean
  WebhookSender webhookSender(DeliveryProperties properties) {
    return new WebhookSender(
        properties.allowPrivateAddresses(), properties.connectTimeout(), properties.totalTimeout());
  }
}
