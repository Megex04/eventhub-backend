package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * A user never receives what is another user's, live or replayed. Each test publishes the other
 * user's notification and then one of the user's own: since the stream delivers in the order it was
 * published, the own one arriving first, alone, proves nothing else came before it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
@Timeout(30)
class StreamIsolationIT extends StreamIT {

  private final UUID alice = UUID.randomUUID();
  private final UUID bob = UUID.randomUUID();

  @Test
  void should_not_deliver_the_other_users_notification_when_both_are_connected_live() {
    try (SseClient forAlice = open(alice);
        SseClient forBob = open(bob)) {
      Notification bobs = recorder.expired(bob);
      Notification alices = recorder.expired(alice);

      List<SseClient.Event> aliceGot = forAlice.nextNotifications(1);
      List<SseClient.Event> bobGot = forBob.nextNotifications(1);

      assertThat(aliceGot).singleElement().satisfies(e -> assertThat(e.id()).isEqualTo(id(alices)));
      assertThat(bobGot).singleElement().satisfies(e -> assertThat(e.id()).isEqualTo(id(bobs)));
      assertThat(aliceGot.getFirst().singleData()).doesNotContain(bobs.id().toString());
    }
  }

  @Test
  void should_not_replay_the_other_users_notifications_when_a_user_resumes() {
    Notification a1 = recorder.expired(alice);
    Notification b1 = recorder.expired(bob);
    Notification a2 = recorder.expired(alice);
    Notification b2 = recorder.expired(bob);

    try (SseClient sse = resume(alice, 0)) {
      Notification live = recorder.expired(alice);

      List<SseClient.Event> got = sse.nextNotifications(3);

      assertThat(got).extracting(SseClient.Event::id).containsExactly(id(a1), id(a2), id(live));
      assertThat(got)
          .allSatisfy(e ->
              assertThat(e.singleData())
                  .doesNotContain(b1.id().toString())
                  .doesNotContain(b2.id().toString()));
    }
  }

  private static String id(Notification notification) {
    return Long.toString(notification.cursor());
  }
}
