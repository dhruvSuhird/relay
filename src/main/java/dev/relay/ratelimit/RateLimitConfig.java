package dev.relay.ratelimit;

import io.lettuce.core.ClientOptions.DisconnectedBehavior;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
class RateLimitConfig {

  @Bean
  WebMvcConfigurer requestLimits(RateLimiter limiter, MeterRegistry metrics) {
    return new WebMvcConfigurer() {
      @Override
      public void addInterceptors(InterceptorRegistry registry) {
        registry
            .addInterceptor(new RequestLimitInterceptor(limiter, metrics))
            .addPathPatterns("/v1/**");
      }
    };
  }

  /** By default, commands would be kept and wait for Redis to come back. */
  @Bean
  LettuceClientOptionsBuilderCustomizer failFastWithoutRedis() {
    return options -> options.disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS);
  }
}
