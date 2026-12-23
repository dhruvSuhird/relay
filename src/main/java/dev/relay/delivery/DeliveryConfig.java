package dev.relay.delivery;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class DeliveryConfig {

  @Bean
  WebhookSender webhookSender(DeliveryProperties properties) {
    return new WebhookSender(
        properties.allowPrivateAddresses(), properties.connectTimeout(), properties.totalTimeout());
  }
}
