package com.eventhub.notification.infrastructure.config;

import com.eventhub.notification.application.port.in.GetUnreadCountUseCase;
import com.eventhub.notification.application.port.in.ListNotificationsUseCase;
import com.eventhub.notification.application.port.in.MarkAllReadUseCase;
import com.eventhub.notification.application.port.in.MarkNotificationReadUseCase;
import com.eventhub.notification.application.port.out.CorrelationIdProvider;
import com.eventhub.notification.application.port.out.IdGenerator;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.application.service.GetUnreadCountService;
import com.eventhub.notification.application.service.ListNotificationsService;
import com.eventhub.notification.application.service.MarkAllReadService;
import com.eventhub.notification.application.service.MarkNotificationReadService;
import com.eventhub.notification.application.service.StreamPolicy;
import com.eventhub.notification.infrastructure.adapter.out.id.UuidV4IdGenerator;
import com.eventhub.notification.infrastructure.adapter.out.persistence.R2dbcNotificationRepository;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.r2dbc.core.DatabaseClient;
import tools.jackson.databind.json.JsonMapper;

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
  NotificationRepository notificationRepository(DatabaseClient client, JsonMapper json) {
    return new R2dbcNotificationRepository(client, json);
  }

  @Bean
  ListNotificationsUseCase listNotificationsUseCase(NotificationRepository repository) {
    return new ListNotificationsService(repository);
  }

  @Bean
  GetUnreadCountUseCase getUnreadCountUseCase(NotificationRepository repository) {
    return new GetUnreadCountService(repository);
  }

  @Bean
  MarkAllReadUseCase markAllReadUseCase(NotificationRepository repository, Clock clock) {
    return new MarkAllReadService(repository, clock);
  }

  @Bean
  MarkNotificationReadUseCase markNotificationReadUseCase(
      NotificationRepository repository, Clock clock) {
    return new MarkNotificationReadService(repository, clock);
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
