package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * The heartbeat is a comment, so it keeps the connection alive without moving the id the client
 * resumes from. The interval is cut down by property so the test does not wait twenty seconds.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "eventhub.notification.streams.heartbeat-interval=150ms")
@WebTest
@Timeout(30)
class StreamHeartbeatIT extends StreamIT {

  @Test
  void should_send_a_keepalive_comment_without_an_id_when_nothing_else_is_sent() {
    try (SseClient sse = open(UUID.randomUUID())) {
      SseClient.Event heartbeat = nextKeepalive(sse);

      assertThat(heartbeat.lines()).singleElement().isEqualTo(": keepalive");
      assertThat(heartbeat.id()).isNull();
      assertThat(heartbeat.event()).isNull();
    }
  }

  @Test
  void should_not_change_the_last_id_when_a_heartbeat_arrives_after_a_notification() {
    UUID user = UUID.randomUUID();
    Notification first = recorder.expired(user);
    long lastIdSeen;
    try (SseClient sse = resume(user, 0)) {
      lastIdSeen = Long.parseLong(sse.nextNotifications(1).getFirst().id());
      assertThat(nextKeepalive(sse).id()).isNull();
    }
    assertThat(lastIdSeen).isEqualTo(first.cursor());

    // Reconnecting with the last id seen gets what came after it, once, and not the first again.
    try (SseClient again = resume(user, lastIdSeen)) {
      Notification second = recorder.expired(user);

      assertThat(again.nextNotifications(1))
          .singleElement()
          .satisfies(e -> assertThat(e.id()).isEqualTo(Long.toString(second.cursor())));
    }
  }

  /** The next heartbeat; the stream may say something else first (it opens with a comment). */
  private static SseClient.Event nextKeepalive(SseClient sse) {
    for (int i = 0; i < 50; i++) {
      SseClient.Event event = sse.next();
      if (event != null && event.isComment() && event.comment().equals("keepalive")) {
        return event;
      }
    }
    throw new AssertionError("no keepalive within 50 events");
  }
}
