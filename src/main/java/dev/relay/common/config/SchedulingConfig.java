package dev.relay.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on {@code @Scheduled}. The jobs themselves are in the modules. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SchedulingConfig {}
