package com.eventhub.notification.infrastructure.adapter.out.live;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import com.eventhub.notification.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A failed live delivery says which notification it was and what kind of failure, never the message
 * of the failure: it may carry a fragment of the payload (an amount, a booking id).
 */
class MicrometerLiveDeliveryFailuresTest {

  private static final String SECRET = "booking-9f3c-total-4321.09";

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final MicrometerLiveDeliveryFailures failures =
      new MicrometerLiveDeliveryFailures(registry);

  private final Notification notification =
      Notification.restore(
          UUID.randomUUID(),
          77,
          UUID.randomUUID(),
          new NotificationPayload.BookingExpired(
              UUID.randomUUID(), UUID.randomUUID(), Instant.parse("2026-12-01T10:00:00Z")),
          Instant.parse("2026-12-01T10:00:00Z"),
          null);

  @Test
  void should_log_the_id_the_cursor_the_type_and_the_class_when_the_delivery_fails() {
    try (LogCapture log = LogCapture.of(MicrometerLiveDeliveryFailures.class)) {
      failures.publishFailed(notification, new IllegalStateException(SECRET));

      assertThat(log.events())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                .contains(notification.id().toString())
                .contains("77")
                .contains("BOOKING_EXPIRED")
                .contains("java.lang.IllegalStateException");
          });
    }
  }

  @Test
  void should_not_log_the_message_of_the_failure_nor_its_stack_when_it_has_payload_in_it() {
    try (LogCapture log = LogCapture.of(MicrometerLiveDeliveryFailures.class)) {
      failures.publishFailed(
          notification, new IllegalStateException(SECRET, new RuntimeException(SECRET)));

      assertThat(log.events())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain(SECRET);
            assertThat(event.getThrowableProxy()).isNull();
          });
    }
  }

  @Test
  void should_count_the_failed_deliveries_when_they_happen() {
    failures.publishFailed(notification, new IllegalStateException(SECRET));
    failures.publishFailed(notification, new IllegalStateException(SECRET));

    assertThat(registry.get("notification.live.delivery.failed").counter().count()).isEqualTo(2.0);
  }
}
