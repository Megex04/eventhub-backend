package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationType;
import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The consumer of booking events on a real RabbitMQ and PostgreSQL: the topology it declares, which
 * routing keys reach the queue, and the happy path of each type that notifies. The binding does not
 * start with the context (see {@code application-test.yml}); this test starts it and stops it, so
 * it is the only consumer of the queue.
 */
@Timeout(120)
class BookingEventsConsumerIT extends BrokerIT {

  static Stream<Arguments> notifying() {
    return Stream.of(
        Arguments.of(BookingEvents.confirmed(), NotificationType.BOOKING_CONFIRMED),
        Arguments.of(BookingEvents.expired(), NotificationType.BOOKING_EXPIRED),
        Arguments.of(BookingEvents.cancelled(), NotificationType.BOOKING_CANCELLED),
        Arguments.of(BookingEvents.paymentRefunded(), NotificationType.PAYMENT_REFUNDED));
  }

  @Test
  void should_declare_the_queue_and_its_dead_letter_queue_when_the_binding_starts() {
    assertThat(admin.getQueueProperties(QUEUE)).isNotNull();
    assertThat(admin.getQueueProperties(DLQ)).isNotNull();
  }

  @Test
  void should_route_only_the_four_keys_that_notify_when_booking_publishes_to_the_exchange() {
    // Stopped, the binding no longer takes messages from the queue, so what the broker routed there
    // can be counted. The queue and the exchange remain declared.
    bindings.stop(BINDING);
    admin.purgeQueue(QUEUE);

    List<Event> published =
        List.of(
            BookingEvents.confirmed(),
            BookingEvents.expired(),
            BookingEvents.cancelled(),
            BookingEvents.paymentRefunded(),
            BookingEvents.created());
    published.forEach(this::publish);
    send("catalog.event.published.v1", "{}".getBytes());

    await().atMost(PATIENCE).until(() -> queued() == 4);
    // Give the broker the time it would need to route a fifth: the count must stay at four.
    await().during(Duration.ofMillis(500)).atMost(PATIENCE).until(() -> queued() == 4);
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("notifying")
  void should_store_a_notification_of_its_type_when_the_event_is_published(
      Event ignoredTemplate, NotificationType expected) {
    UUID user = UUID.randomUUID();
    Event event =
        switch (expected) {
          case BOOKING_CONFIRMED -> BookingEvents.confirmed(UUID.randomUUID(), user);
          case BOOKING_EXPIRED -> BookingEvents.expired(UUID.randomUUID(), user);
          case BOOKING_CANCELLED -> BookingEvents.cancelled(UUID.randomUUID(), user);
          case PAYMENT_REFUNDED -> BookingEvents.paymentRefunded(UUID.randomUUID(), user);
        };

    publish(event);

    await()
        .atMost(PATIENCE)
        .untilAsserted(() -> {
          List<Notification> stored = notificationsOf(user);
          assertThat(stored).hasSize(1);
          assertThat(stored.getFirst().type()).isEqualTo(expected);
        });
    assertThat(queued()).isZero();
  }

  // ---- helpers ----

  private void publish(Event event) {
    send(event.routingKey(), event.body());
  }
}
