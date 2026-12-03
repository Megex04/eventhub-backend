package com.eventhub.notification.infrastructure.config;

import com.eventhub.notification.application.port.in.GetUnreadCountUseCase;
import com.eventhub.notification.application.port.in.ListNotificationsUseCase;
import com.eventhub.notification.application.port.in.MarkAllReadUseCase;
import com.eventhub.notification.application.port.in.MarkNotificationReadUseCase;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase;
import com.eventhub.notification.application.port.out.CorrelationIdProvider;
import com.eventhub.notification.application.port.out.IdGenerator;
import com.eventhub.notification.application.port.out.LiveDeliveryFailures;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.application.port.out.StreamClosures;
import com.eventhub.notification.application.port.out.StreamSlots;
import com.eventhub.notification.application.service.GetUnreadCountService;
import com.eventhub.notification.application.service.ListNotificationsService;
import com.eventhub.notification.application.service.MarkAllReadService;
import com.eventhub.notification.application.service.MarkNotificationReadService;
import com.eventhub.notification.application.service.RecordNotificationService;
import com.eventhub.notification.application.service.StreamNotificationsService;
import com.eventhub.notification.application.service.StreamPolicy;
import com.eventhub.notification.infrastructure.adapter.in.messaging.ConsumerShutdown;
import com.eventhub.notification.infrastructure.adapter.out.id.UuidV4IdGenerator;
import com.eventhub.notification.infrastructure.adapter.out.live.InMemoryStreamSlots;
import com.eventhub.notification.infrastructure.adapter.out.live.MicrometerLiveDeliveryFailures;
import com.eventhub.notification.infrastructure.adapter.out.live.MicrometerStreamClosures;
import com.eventhub.notification.infrastructure.adapter.out.live.SinkNotificationBroadcaster;
import com.eventhub.notification.infrastructure.adapter.out.live.StreamsShutdown;
import com.eventhub.notification.infrastructure.adapter.out.persistence.R2dbcNotificationRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.stream.binding.BindingsLifecycleController;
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

  /** In memory, of this instance only: the scaling path is in ADR 0009. */
  @Bean
  SinkNotificationBroadcaster notificationBroadcaster() {
    return new SinkNotificationBroadcaster();
  }

  /** Stops the consumer before the streams close and the web server waits: see the class. */
  @Bean
  ConsumerShutdown consumerShutdown(BindingsLifecycleController bindings) {
    return new ConsumerShutdown(bindings, "bookingEvents-in-0");
  }

  /** Ends the open streams at shutdown, before the web server waits for them. */
  @Bean
  StreamsShutdown streamsShutdown(SinkNotificationBroadcaster broadcaster) {
    return new StreamsShutdown(broadcaster);
  }

  /** The concrete type, because the metric of open streams reads its total. */
  @Bean
  InMemoryStreamSlots streamSlots(NotificationProperties properties) {
    return new InMemoryStreamSlots(properties.streams().maxPerUser());
  }

  @Bean
  StreamClosures streamClosures(MeterRegistry registry, InMemoryStreamSlots slots) {
    return new MicrometerStreamClosures(registry, slots);
  }

  @Bean
  LiveDeliveryFailures liveDeliveryFailures(MeterRegistry registry) {
    return new MicrometerLiveDeliveryFailures(registry);
  }

  @Bean
  RecordNotificationUseCase recordNotificationUseCase(
      NotificationRepository repository,
      NotificationBroadcaster broadcaster,
      IdGenerator ids,
      Clock clock,
      LiveDeliveryFailures failures) {
    return new RecordNotificationService(repository, broadcaster, ids, clock, failures);
  }

  @Bean
  StreamNotificationsUseCase streamNotificationsUseCase(
      NotificationRepository repository,
      NotificationBroadcaster broadcaster,
      StreamSlots slots,
      StreamPolicy policy,
      Clock clock,
      StreamClosures closures) {
    return new StreamNotificationsService(repository, broadcaster, slots, policy, clock, closures);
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
