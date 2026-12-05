package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.infrastructure.adapter.out.live.StreamsShutdown;
import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import com.eventhub.notification.support.SseClient;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A real stream over real HTTP, and the shutdown of the streams: the client must see the end of the
 * stream within seconds (found by the smoke test: an open stream held the graceful shutdown of the
 * server for its whole timeout). The lifecycle is stopped and started again, so the shared context
 * stays usable, which also proves that a restarted service delivers again.
 */
class StreamShutdownIT extends BrokerIT {

  @Autowired private StreamsShutdown streamsShutdown;

  private double closed(String reason) {
    return registry.get("notification.stream.closed").tag("reason", reason).counter().count();
  }

  @Test
  void should_end_the_stream_for_the_client_within_seconds_when_the_streams_are_shut_down() {
    UUID user = UUID.randomUUID();
    double before = closed("shutdown");
    double clientBefore = closed("client_disconnect");
    double errorBefore = closed("error");
    try (SseClient stream = open(user)) {
      long start = System.nanoTime();

      streamsShutdown.stop();
      try {
        SseClient.Event event;
        do {
          event = stream.next();
        } while (event != null);
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(took).as("time until the client saw the end").isLessThan(Duration.ofSeconds(5));
        await().atMost(Duration.ofSeconds(5)).until(() -> closed("shutdown") == before + 1);
        assertThat(closed("client_disconnect")).isEqualTo(clientBefore);
        assertThat(closed("error")).isEqualTo(errorBefore);
      } finally {
        streamsShutdown.start();
      }
    }
  }

  @Test
  void should_deliver_on_a_new_stream_when_the_streams_were_shut_down_and_started_again() {
    streamsShutdown.stop();
    streamsShutdown.start();
    UUID user = UUID.randomUUID();
    Event event = BookingEvents.confirmed(UUID.randomUUID(), user);
    try (SseClient stream = open(user)) {
      send(event.routingKey(), event.body());

      assertThat(stream.nextNotifications(1)).hasSize(1);
    }
  }
}
