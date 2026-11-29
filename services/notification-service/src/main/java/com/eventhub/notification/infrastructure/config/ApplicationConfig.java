package com.eventhub.notification.infrastructure.config;

import com.eventhub.notification.application.port.out.CorrelationIdProvider;
import com.eventhub.notification.application.port.out.IdGenerator;
import com.eventhub.notification.application.service.StreamPolicy;
import com.eventhub.notification.infrastructure.adapter.out.id.UuidV4IdGenerator;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the application to its adapters: the application layer itself carries no Spring. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationProperties.class)
class ApplicationConfig {

  /** UTC everywhere (CLAUDE.md); nothing reads the system clock directly. */
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  IdGenerator idGenerator() {
    return new UuidV4IdGenerator();
  }

  @Bean
  CorrelationIdProvider correlationIdProvider() {
    return new MdcCorrelationIdProvider();
  }

  @Bean
  StreamPolicy streamPolicy(NotificationProperties properties) {
    NotificationProperties.Streams streams = properties.streams();
    return new StreamPolicy(
        streams.resumePageSize(),
        streams.liveBufferCapacity(),
        streams.heartbeatInterval(),
        streams.subscribeWithin(),
        streams.retryAfter());
  }
}
