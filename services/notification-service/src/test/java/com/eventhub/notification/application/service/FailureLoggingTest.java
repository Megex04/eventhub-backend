package com.eventhub.notification.application.service;

import static com.eventhub.notification.application.service.AppEnv.ALICE;
import static com.eventhub.notification.application.service.AppEnv.NOW;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Result;
import com.eventhub.notification.application.port.in.StreamEvent;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.infrastructure.adapter.out.live.MicrometerLiveDeliveryFailures;
import com.eventhub.notification.infrastructure.adapter.out.live.MicrometerStreamClosures;
import com.eventhub.notification.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.subscriber.TestSubscriber;

/**
 * The real adapters behind the real use cases, with failures whose message carries a value from a
 * payload: the value must not reach a log, because logs leave the service and payloads must not.
 */
class FailureLoggingTest {

  private static final String SECRET = "booking-9f3c-total-4321.09";

  private final AppEnv env = new AppEnv();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  @Test
  void should_store_and_acknowledge_but_not_log_the_message_when_the_live_delivery_fails() {
    NotificationBroadcaster failing =
        new NotificationBroadcaster() {
          @Override
          public Mono<Void> publish(com.eventhub.notification.domain.Notification notification) {
            return Mono.error(new IllegalStateException(SECRET));
          }

          @Override
          public Flux<com.eventhub.notification.domain.Notification> subscribe(
              java.util.UUID userId) {
            return Flux.never();
          }
        };
    RecordNotificationService record =
        new RecordNotificationService(
            env.repository,
            failing,
            env.ids,
            env.clock,
            new MicrometerLiveDeliveryFailures(registry));
    Map<String, Object> data =
        Map.of(
            "userId", ALICE.toString(),
            "bookingId", env.ids.newId().toString(),
            "eventId", env.ids.newId().toString(),
            "expiredAt", NOW.toString());

    try (LogCapture log = LogCapture.of(MicrometerLiveDeliveryFailures.class)) {
      Result result = record.record(new Command("message-1", "BookingExpired", data)).block();

      assertThat(result).isInstanceOf(Result.Recorded.class);
      assertThat(log.events())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain(SECRET);
            assertThat(event.getThrowableProxy()).isNull();
          });
    }
  }

  @Test
  void should_not_log_the_message_when_a_stream_fails_with_a_message_that_has_a_payload_in_it() {
    env.seed(ALICE, 3);
    env.repository.failFindAfterWith(new IllegalStateException(SECRET));
    StreamNotificationsUseCase streams =
        new StreamNotificationsService(
            env.repository,
            env.broadcaster,
            env.slots,
            AppEnv.POLICY,
            env.clock,
            new MicrometerStreamClosures(registry, env.slots));
    TestSubscriber<StreamEvent> client = TestSubscriber.create();

    try (LogCapture log = LogCapture.of(MicrometerStreamClosures.class)) {
      OpenStream stream =
          streams
              .open(
                  new StreamNotificationsUseCase.Command(
                      ALICE, OptionalLong.of(0), NOW.plus(Duration.ofDays(1))))
              .block();
      stream.events().subscribe(client);

      assertThat(log.events())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains("java.lang.IllegalStateException")
                .doesNotContain(SECRET);
            assertThat(event.getThrowableProxy()).isNull();
          });
    }
  }
}
