package com.eventhub.notification.infrastructure.adapter.out.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import reactor.test.subscriber.TestSubscriber;

class SinkNotificationBroadcasterTest {

  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");
  private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
  private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-0000000000a2");

  private final SinkNotificationBroadcaster broadcaster = new SinkNotificationBroadcaster();

  @Test
  void should_deliver_the_notification_when_a_subscriber_of_its_user_is_listening() {
    TestSubscriber<Notification> alice = TestSubscriber.create();
    broadcaster.subscribe(ALICE).subscribe(alice);

    Notification sent = notification(ALICE, 1);
    broadcaster.publish(sent).block();

    assertThat(alice.getReceivedOnNext()).containsExactly(sent);
  }

  @Test
  void should_not_deliver_it_when_the_subscriber_is_another_user() {
    TestSubscriber<Notification> bob = TestSubscriber.create();
    broadcaster.subscribe(BOB).subscribe(bob);

    broadcaster.publish(notification(ALICE, 1)).block();

    assertThat(bob.getReceivedOnNext()).isEmpty();
  }

  @Test
  void should_deliver_it_to_every_stream_when_the_same_user_has_several_open() {
    TestSubscriber<Notification> first = TestSubscriber.create();
    TestSubscriber<Notification> second = TestSubscriber.create();
    broadcaster.subscribe(ALICE).subscribe(first);
    broadcaster.subscribe(ALICE).subscribe(second);

    broadcaster.publish(notification(ALICE, 1)).block();

    assertThat(first.getReceivedOnNext()).hasSize(1);
    assertThat(second.getReceivedOnNext()).hasSize(1);
  }

  @Test
  void should_not_replay_anything_when_a_subscriber_arrives_later() {
    broadcaster.publish(notification(ALICE, 1)).block();

    TestSubscriber<Notification> late = TestSubscriber.create();
    broadcaster.subscribe(ALICE).subscribe(late);

    assertThat(late.getReceivedOnNext()).isEmpty();
  }

  @Test
  void should_not_fail_the_publisher_when_nobody_is_subscribed() {
    broadcaster.publish(notification(ALICE, 1)).block();

    assertThat(broadcaster.subscribers()).isZero();
  }

  @Test
  void should_count_subscribers_and_forget_them_when_they_cancel() {
    TestSubscriber<Notification> first = TestSubscriber.create();
    TestSubscriber<Notification> second = TestSubscriber.create();
    broadcaster.subscribe(ALICE).subscribe(first);
    broadcaster.subscribe(BOB).subscribe(second);
    assertThat(broadcaster.subscribers()).isEqualTo(2);

    first.cancel();
    second.cancel();

    assertThat(broadcaster.subscribers()).isZero();
  }

  private static Notification notification(UUID user, long cursor) {
    return NewNotification.of(
            UUID.randomUUID(),
            user,
            "message-" + cursor,
            new NotificationPayload.BookingExpired(UUID.randomUUID(), UUID.randomUUID(), T0),
            T0)
        .persistedWith(cursor);
  }
}
