package com.eventhub.notification.infrastructure.adapter.out.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.SmartLifecycle;
import reactor.test.StepVerifier;

/** Stopping the service ends the live sources, so no stream holds the graceful shutdown. */
class StreamsShutdownTest {

  private final SinkNotificationBroadcaster broadcaster = new SinkNotificationBroadcaster();
  private final StreamsShutdown lifecycle = new StreamsShutdown(broadcaster);

  @Test
  void should_complete_every_subscriber_when_the_lifecycle_stops() {
    var subscriber = broadcaster.subscribe(UUID.randomUUID()).as(StepVerifier::create);

    lifecycle.start();
    var verification = subscriber.expectComplete().verifyLater();
    lifecycle.stop();

    verification.verify(Duration.ofSeconds(5));
    assertThat(lifecycle.isRunning()).isFalse();
  }

  @Test
  void should_ignore_what_is_published_after_the_streams_closed_when_a_message_was_in_flight() {
    lifecycle.start();
    lifecycle.stop();

    StepVerifier.create(broadcaster.publish(aNotification()))
        .expectComplete()
        .verify(Duration.ofSeconds(5));
  }

  @Test
  void
      should_stop_before_the_web_server_starts_its_graceful_shutdown_when_the_phases_are_compared() {
    // A higher phase stops earlier; the graceful shutdown of the server is at DEFAULT_PHASE - 1024.
    assertThat(lifecycle.getPhase()).isGreaterThan(SmartLifecycle.DEFAULT_PHASE - 1024);
  }

  private static Notification aNotification() {
    return aNotification(UUID.randomUUID());
  }

  private static Notification aNotification(UUID user) {
    Instant at = Instant.parse("2026-12-01T10:00:00Z");
    return NewNotification.of(
            UUID.randomUUID(),
            user,
            "message",
            new NotificationPayload.BookingExpired(UUID.randomUUID(), UUID.randomUUID(), at),
            at)
        .persistedWith(1);
  }

  @Test
  void should_deliver_again_when_the_lifecycle_starts_after_it_stopped() {
    UUID user = UUID.randomUUID();
    lifecycle.start();
    lifecycle.stop();
    lifecycle.start();
    var received = new java.util.ArrayList<Notification>();
    var subscription = broadcaster.subscribe(user).subscribe(received::add);

    broadcaster.publish(aNotification(user)).block(Duration.ofSeconds(5));

    assertThat(received).hasSize(1);
    subscription.dispose();
  }
}
