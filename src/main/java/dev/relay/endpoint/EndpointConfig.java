package dev.relay.endpoint;

import dev.relay.common.config.RelayProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class EndpointConfig {

  @Bean
  EndpointUrlPolicy endpointUrlPolicy(RelayProperties properties) {
    return new EndpointUrlPolicy(properties.endpoints().allowHttp());
  }
}
