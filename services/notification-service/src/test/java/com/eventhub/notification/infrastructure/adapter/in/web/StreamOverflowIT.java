package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.application.stream.StreamCloseReason;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.infrastructure.adapter.out.live.MicrometerStreamClosures;
import com.eventhub.notification.support.NotificationFixtures;
import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * A client that does not read is closed on instead of being trimmed. How many events fit before
 * that depends on the buffers of the operating system, so the test does not count them: it keeps
 * publishing until the server gives up on the client, and then checks what the client did receive.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "eventhub.notification.streams.live-buffer-capacity=2")
@WebTest
@Timeout(90)
class StreamOverflowIT extends StreamIT {

  private static final long FIRST = 1_000_000_000L;
  private static final int BATCH = 2_000;

  @Autowired private MeterRegistry registry;

  @Test
  void should_close_with_an_overflow_and_leave_an_ordered_prefix_when_the_client_does_not_read() {
    UUID user = UUID.randomUUID();
    double before = overflows();
    AtomicLong next = new AtomicLong(FIRST);

    try (SseClient sse = open(user)) {
      assertThat(sse.status()).isEqualTo(200);

      // The client reads nothing. Publish until the server closes on it.
      await()
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofMillis(20))
          .until(() -> {
            publish(user, next, BATCH);
            return overflows() > before;
          });
      long lastPublished = next.get() - 1;

      List<Long> cursors = new ArrayList<>();
      for (SseClient.Event event = sse.next(); event != null; event = sse.next()) {
        if (event.isNotification()) {
          cursors.add(Long.parseLong(event.id()));
        }
      }

      // The flow ends like any other end (reading it did not fail). What arrived is the start of
      // what was published: in order, with no duplicate and no gap, and nothing beyond it.
      assertThat(cursors).isNotEmpty();
      assertThat(cursors)
          .isEqualTo(LongStream.range(FIRST, FIRST + cursors.size()).boxed().toList());
      assertThat(cursors.getLast()).isLessThanOrEqualTo(lastPublished);
    }
  }

  // ---- helpers ----

  /** Published straight to the broadcaster: no database, so a large number costs nothing. */
  private void publish(UUID user, AtomicLong next, int count) {
    Instant now = Instant.parse("2026-12-01T10:00:00Z");
    for (int i = 0; i < count; i++) {
      Notification notification =
          Notification.restore(
              UUID.randomUUID(),
              next.getAndIncrement(),
              user,
              NotificationFixtures.expired(now),
              now,
              null);
      broadcaster.publish(notification).block();
    }
  }

  private double overflows() {
    return registry
        .get("notification.stream.closed")
        .tag("reason", MicrometerStreamClosures.label(StreamCloseReason.OVERFLOW))
        .counter()
        .count();
  }
}
