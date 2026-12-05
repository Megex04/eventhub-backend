package com.eventhub.notification.application.service;

import static com.eventhub.notification.application.service.AppEnv.ALICE;
import static com.eventhub.notification.application.service.AppEnv.BOB;
import static com.eventhub.notification.application.service.AppEnv.MAX_STREAMS;
import static com.eventhub.notification.application.service.AppEnv.NOW;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.StreamEvent;
import com.eventhub.notification.application.port.in.StreamEvent.Heartbeat;
import com.eventhub.notification.application.port.in.StreamEvent.NotificationEvent;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase.Command;
import com.eventhub.notification.application.port.in.StreamOverflowException;
import com.eventhub.notification.application.port.in.TooManyStreamsException;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.domain.Notification;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import reactor.test.subscriber.TestSubscriber;

/**
 * The resumable stream: replay what was missed from the database in pages, then go live, without
 * losing or repeating a notification whatever happens between the subscription, the reads and the
 * live arrivals. Everything is deterministic: fakes with hooks at exact points of a read, and
 * virtual time for heartbeats and token expiry.
 */
class StreamNotificationsServiceTest {

  private static final Instant FAR = NOW.plus(Duration.ofHours(1));

  private final AppEnv env = new AppEnv();

  // ---- resuming: pages, order, exactly once ----

  @Test
  void should_deliver_1203_notifications_once_and_in_order_when_three_arrive_during_the_resume() {
    env.seed(ALICE, 1200);
    List<Notification> arrivals = new ArrayList<>();
    // Between the first and the second page of the replay, three new ones are committed.
    env.repository.beforeFindAfter(call -> {
      if (call == 2) {
        for (int i = 0; i < 3; i++) {
          arrivals.add(env.arrive(ALICE));
        }
      }
    });

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(0));

    assertThat(cursorsOf(received)).containsExactlyElementsOf(range(1, 1203));
    assertThat(arrivals).hasSize(3);
  }

  @Test
  void should_read_the_database_in_pages_of_the_configured_size_when_many_are_pending() {
    env.seed(ALICE, 1200);

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(0));

    assertThat(cursorsOf(received)).hasSize(1200);
    // 500 + 500 + 200: the short third page is what ends the replay.
    assertThat(env.repository.findAfterCalls()).isEqualTo(3);
  }

  @ParameterizedTest
  @CsvSource({"4,2,3", "7,3,3", "6,3,3", "0,2,1", "1,2,1", "2,2,2"})
  void should_stop_reading_at_the_first_short_page_when_the_pending_are_a_multiple_or_not(
      int pending, int pageSize, int expectedReads) {
    env.seed(ALICE, pending);

    TestSubscriber<StreamEvent> received =
        open(env.streams(new StreamPolicy(pageSize, 100, Duration.ofSeconds(20))), ALICE, 0);

    assertThat(cursorsOf(received)).containsExactlyElementsOf(range(1, pending));
    assertThat(env.repository.findAfterCalls()).isEqualTo(expectedReads);
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3})
  void should_deliver_once_a_notification_when_it_is_committed_before_each_read_of_the_replay(
      int beforeRead) {
    env.seed(ALICE, 1200);
    env.repository.beforeFindAfter(call -> {
      if (call == beforeRead) {
        env.arrive(ALICE);
      }
    });

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(0));

    assertThat(cursorsOf(received)).containsExactlyElementsOf(range(1, 1201));
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3})
  void should_deliver_once_a_notification_when_it_is_committed_right_after_each_read_of_the_replay(
      int afterRead) {
    env.seed(ALICE, 1200);
    // Committed after the rows of that read were chosen: only the live source can deliver it.
    env.repository.afterFindAfter(call -> {
      if (call == afterRead) {
        env.arrive(ALICE);
      }
    });

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(0));

    assertThat(cursorsOf(received)).containsExactlyElementsOf(range(1, 1201));
  }

  @Test
  void should_deliver_once_a_notification_when_it_arrives_between_the_subscription_and_the_end() {
    env.seed(ALICE, 3);
    env.repository.beforeFindAfter(call -> env.arrive(ALICE));

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(0));

    assertThat(cursorsOf(received)).containsExactly(1L, 2L, 3L, 4L);
  }

  @Test
  void should_replay_only_what_follows_the_last_event_id_when_it_is_given() {
    List<Notification> stored = env.seed(ALICE, 5);

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(stored.get(2).cursor()));

    assertThat(cursorsOf(received)).containsExactly(4L, 5L);
  }

  @Test
  void should_go_live_keeping_the_order_when_the_replay_has_finished() {
    env.seed(ALICE, 2);
    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(0));

    env.arrive(ALICE);
    env.arrive(ALICE);

    assertThat(cursorsOf(received)).containsExactly(1L, 2L, 3L, 4L);
  }

  @Test
  void should_resume_exactly_once_when_the_client_reconnects_repeatedly() {
    List<Long> everything = new ArrayList<>();
    long lastSeen = 0;
    for (int round = 0; round < 10; round++) {
      env.seed(ALICE, 7);
      TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(lastSeen));
      List<Long> got = cursorsOf(received);
      received.cancel();
      everything.addAll(got);
      lastSeen = got.get(got.size() - 1);
    }

    assertThat(everything).containsExactlyElementsOf(range(1, 70));
  }

  // ---- no Last-Event-ID, a future one, an invalid one ----

  @Test
  void should_send_only_new_notifications_and_read_nothing_when_there_is_no_last_event_id() {
    env.seed(ALICE, 5);

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.empty());
    env.arrive(ALICE);

    assertThat(cursorsOf(received)).containsExactly(6L);
    assertThat(env.repository.findAfterCalls()).isZero();
  }

  @Test
  void should_be_live_only_without_error_when_the_last_event_id_is_in_the_future() {
    env.seed(ALICE, 3);

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(9_999_999));
    env.arrive(ALICE);

    assertThat(received.isTerminatedOrCancelled()).isFalse();
    assertThat(cursorsOf(received)).containsExactly(4L);
  }

  @Test
  void should_fail_with_an_invalid_value_when_the_last_event_id_is_negative() {
    StepVerifier.create(env.streams().open(new Command(ALICE, OptionalLong.of(-1), FAR)))
        .expectError(InvalidValueException.class)
        .verify();

    assertThat(env.slots.totalActive()).isZero();
  }

  // ---- live: nothing at or below the last cursor sent ----

  @Test
  void should_discard_a_live_notification_already_sent_when_it_is_published_twice() {
    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.empty());

    env.arriveTwice(ALICE);
    env.arrive(ALICE);

    assertThat(cursorsOf(received)).containsExactly(1L, 2L);
  }

  @Test
  void should_discard_a_live_notification_when_its_cursor_is_below_the_last_one_sent() {
    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.empty());
    Notification first = env.arrive(ALICE);
    env.arrive(ALICE);

    env.broadcaster.publish(first).block();

    assertThat(cursorsOf(received)).containsExactly(1L, 2L);
  }

  // ---- isolation ----

  @Test
  void
      should_never_deliver_one_users_notifications_to_another_users_stream_when_both_are_connected() {
    TestSubscriber<StreamEvent> alice = open(ALICE, OptionalLong.empty());
    TestSubscriber<StreamEvent> bob = open(BOB, OptionalLong.empty());

    Notification forAlice = env.arrive(ALICE);
    Notification forBob = env.arrive(BOB);
    env.arrive(ALICE);

    assertThat(cursorsOf(alice)).containsExactly(forAlice.cursor(), 3L);
    assertThat(cursorsOf(bob)).containsExactly(forBob.cursor());
  }

  @Test
  void should_not_replay_another_users_notifications_when_resuming() {
    env.seed(BOB, 4);
    env.seed(ALICE, 2);

    TestSubscriber<StreamEvent> alice = open(ALICE, OptionalLong.of(0));

    assertThat(cursorsOf(alice)).containsExactly(5L, 6L);
  }

  // ---- backpressure: a client that cannot keep up is disconnected, never silently trimmed ----

  @Test
  void should_close_with_an_overflow_when_the_live_buffer_fills_up_while_the_client_is_slow() {
    StreamNotificationsService service =
        env.streams(new StreamPolicy(500, 3, Duration.ofSeconds(20)));
    OpenStream stream = service.open(new Command(ALICE, OptionalLong.empty(), FAR)).block();
    TestSubscriber<StreamEvent> slow = TestSubscriber.builder().initialRequest(0).build();
    stream.events().subscribe(slow);

    // The buffer holds 3 and the pipeline one more in flight: the sixth does not fit.
    for (int i = 0; i < 6; i++) {
      env.arrive(ALICE);
    }

    assertThat(slow.isTerminated()).isTrue();
    assertThat(slow.expectTerminalError()).isInstanceOf(StreamOverflowException.class);
    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.broadcaster.subscribers()).isZero();
  }

  @Test
  void should_close_with_an_overflow_when_the_buffer_fills_up_during_the_replay() {
    env.seed(ALICE, 2);
    StreamNotificationsService service =
        env.streams(new StreamPolicy(500, 2, Duration.ofSeconds(20)));
    env.repository.beforeFindAfter(call -> {
      for (int i = 0; i < 3; i++) {
        env.arrive(ALICE);
      }
    });
    OpenStream stream = service.open(new Command(ALICE, OptionalLong.of(0), FAR)).block();
    TestSubscriber<StreamEvent> received = TestSubscriber.create();

    stream.events().subscribe(received);

    assertThat(received.expectTerminalError()).isInstanceOf(StreamOverflowException.class);
    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.broadcaster.subscribers()).isZero();
  }

  @Test
  void should_let_the_client_recover_everything_when_it_reconnects_after_an_overflow() {
    StreamNotificationsService service =
        env.streams(new StreamPolicy(500, 2, Duration.ofSeconds(20)));
    TestSubscriber<StreamEvent> slow = TestSubscriber.builder().initialRequest(0).build();
    service.open(new Command(ALICE, OptionalLong.empty(), FAR)).block().events().subscribe(slow);
    for (int i = 0; i < 5; i++) {
      env.arrive(ALICE);
    }
    assertThat(slow.isTerminated()).isTrue();

    TestSubscriber<StreamEvent> reconnected = open(ALICE, OptionalLong.of(0));

    assertThat(cursorsOf(reconnected)).containsExactly(1L, 2L, 3L, 4L, 5L);
  }

  // ---- failures of the replay ----

  @Test
  void should_fail_the_stream_and_free_everything_when_the_replay_read_fails() {
    env.seed(ALICE, 3);
    env.repository.failFindAfterWith(new IllegalStateException("database is down"));

    TestSubscriber<StreamEvent> received = open(ALICE, OptionalLong.of(0));

    assertThat(received.expectTerminalError()).isInstanceOf(IllegalStateException.class);
    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.broadcaster.subscribers()).isZero();
  }

  // ---- slots ----

  @Test
  void should_answer_too_many_streams_before_any_stream_exists_when_the_sixth_opens() {
    List<OpenStream> open = openMany(ALICE, MAX_STREAMS);

    StepVerifier.create(env.streams().open(new Command(ALICE, OptionalLong.empty(), FAR)))
        .expectError(TooManyStreamsException.class)
        .verify();

    assertThat(open).hasSize(MAX_STREAMS);
    assertThat(env.slots.active(ALICE)).isEqualTo(MAX_STREAMS);
  }

  @Test
  void should_not_count_the_streams_of_one_user_against_another_when_the_first_is_at_the_limit() {
    openMany(ALICE, MAX_STREAMS);

    StepVerifier.create(env.streams().open(new Command(BOB, OptionalLong.empty(), FAR)))
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void should_open_again_when_a_stream_was_cancelled_by_the_client() {
    List<TestSubscriber<StreamEvent>> streams = new ArrayList<>();
    for (int i = 0; i < MAX_STREAMS; i++) {
      streams.add(open(ALICE, OptionalLong.empty()));
    }

    streams.get(0).cancel();

    StepVerifier.create(env.streams().open(new Command(ALICE, OptionalLong.empty(), FAR)))
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void should_free_the_slot_when_a_stream_is_closed_without_ever_being_subscribed() {
    List<OpenStream> open = openMany(ALICE, MAX_STREAMS);

    open.get(0).close();

    assertThat(env.slots.active(ALICE)).isEqualTo(MAX_STREAMS - 1);
  }

  @Test
  void should_free_the_slot_once_when_a_stream_is_closed_and_then_cancelled() {
    OpenStream stream = env.streams().open(new Command(ALICE, OptionalLong.empty(), FAR)).block();
    openMany(ALICE, 2);
    TestSubscriber<StreamEvent> subscriber = TestSubscriber.create();
    stream.events().subscribe(subscriber);

    stream.close();
    subscriber.cancel();
    stream.close();

    assertThat(env.slots.active(ALICE)).isEqualTo(2);
  }

  // ---- heartbeat and token expiry (virtual time) ----

  @Test
  void should_send_a_heartbeat_every_interval_when_nothing_else_is_sent() {
    StepVerifier.withVirtualTime(() -> eventsOf(ALICE, OptionalLong.empty(), FAR))
        .expectSubscription()
        .expectNoEvent(Duration.ofSeconds(19))
        .thenAwait(Duration.ofSeconds(1))
        .expectNext(new Heartbeat())
        .expectNoEvent(Duration.ofSeconds(19))
        .thenAwait(Duration.ofSeconds(1))
        .expectNext(new Heartbeat())
        .thenCancel()
        .verify();
  }

  @Test
  void should_interleave_a_notification_between_heartbeats_when_one_arrives() {
    StepVerifier.withVirtualTime(() -> eventsOf(ALICE, OptionalLong.empty(), FAR))
        .expectSubscription()
        .thenAwait(Duration.ofSeconds(20))
        .expectNext(new Heartbeat())
        .then(() -> env.arrive(ALICE))
        .expectNextMatches(e -> e instanceof NotificationEvent n && n.notification().cursor() == 1)
        .thenAwait(Duration.ofSeconds(20))
        .expectNext(new Heartbeat())
        .thenCancel()
        .verify();
  }

  @Test
  void should_complete_the_stream_when_the_token_expires_and_free_the_slot() {
    Instant expiresAt = NOW.plusSeconds(30);

    StepVerifier.withVirtualTime(() -> eventsOf(ALICE, OptionalLong.empty(), expiresAt))
        .expectSubscription()
        .thenAwait(Duration.ofSeconds(20))
        .expectNext(new Heartbeat())
        .thenAwait(Duration.ofSeconds(10))
        .expectComplete()
        .verify();

    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.broadcaster.subscribers()).isZero();
  }

  @Test
  void should_complete_at_once_when_the_token_has_already_expired() {
    StepVerifier.withVirtualTime(() -> eventsOf(ALICE, OptionalLong.empty(), NOW.minusSeconds(5)))
        .expectSubscription()
        .thenAwait(Duration.ofMillis(1))
        .expectComplete()
        .verify();

    assertThat(env.slots.totalActive()).isZero();
  }

  @Test
  void should_free_everything_when_the_client_vanishes_and_the_heartbeat_write_cancels() {
    StepVerifier.withVirtualTime(() -> eventsOf(ALICE, OptionalLong.empty(), FAR))
        .expectSubscription()
        .thenAwait(Duration.ofSeconds(20))
        .expectNext(new Heartbeat())
        // The write of the next heartbeat fails because nobody is there: the web layer cancels.
        .thenCancel()
        .verify();

    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.broadcaster.subscribers()).isZero();
  }

  @Test
  void should_keep_the_stream_open_when_the_client_does_not_read_and_heartbeats_keep_ticking() {
    // A client with no demand for five minutes: fifteen heartbeats come due and cannot be taken.
    StepVerifier.withVirtualTime(() -> eventsOf(ALICE, OptionalLong.empty(), FAR), 0)
        .expectSubscription()
        .expectNoEvent(Duration.ofMinutes(5))
        .thenRequest(1)
        .expectNext(new Heartbeat())
        .thenCancel()
        .verify();

    assertThat(env.slots.totalActive()).isZero();
  }

  // ---- a slot taken but never used is given back (the response was never written) ----

  @Test
  void should_free_the_slot_when_nobody_subscribes_to_the_stream_within_the_limit() {
    StepVerifier.withVirtualTime(
            () -> env.streams().open(new Command(ALICE, OptionalLong.empty(), FAR)))
        .expectNextCount(1)
        .then(() -> assertThat(env.slots.active(ALICE)).isEqualTo(1))
        .thenAwait(Duration.ofSeconds(14))
        .then(() -> assertThat(env.slots.active(ALICE)).isEqualTo(1))
        .thenAwait(Duration.ofSeconds(1))
        .then(() -> assertThat(env.slots.active(ALICE)).isZero())
        .verifyComplete();
  }

  @Test
  void should_keep_the_slot_and_the_stream_open_when_it_was_subscribed_and_60_seconds_pass() {
    StepVerifier.withVirtualTime(() -> eventsOf(ALICE, OptionalLong.empty(), FAR))
        .expectSubscription()
        .thenAwait(Duration.ofSeconds(60))
        // Three heartbeats (20, 40, 60 s): the stream lives on, and so does its slot.
        .expectNextCount(3)
        .then(() -> assertThat(env.slots.active(ALICE)).isEqualTo(1))
        .thenCancel()
        .verify();

    assertThat(env.slots.active(ALICE)).isZero();
  }

  @Test
  void should_not_free_a_slot_twice_when_the_stream_is_closed_and_the_limit_passes() {
    openMany(ALICE, 2);
    StepVerifier.withVirtualTime(() ->
            env.streams()
                .open(new Command(ALICE, OptionalLong.empty(), FAR))
                .doOnNext(OpenStream::close))
        .expectNextCount(1)
        .thenAwait(Duration.ofSeconds(30))
        .verifyComplete();

    assertThat(env.slots.active(ALICE)).isEqualTo(2);
  }

  @Test
  void should_use_the_default_limits_when_the_policy_has_only_the_three_main_values() {
    StreamPolicy policy = new StreamPolicy(500, 100, Duration.ofSeconds(20));

    assertThat(policy.subscribeWithin()).isEqualTo(Duration.ofSeconds(15));
    assertThat(policy.retryAfter()).isEqualTo(Duration.ofSeconds(5));
  }

  @Test
  void should_tell_the_client_the_whole_seconds_it_must_wait_when_retry_after_is_exact() {
    assertThat(policyWithRetryAfter(Duration.ofSeconds(7)).retryAfterSeconds()).isEqualTo(7);
    assertThat(policyWithRetryAfter(Duration.ofSeconds(1)).retryAfterSeconds()).isEqualTo(1);
  }

  @Test
  void should_round_the_wait_up_when_retry_after_has_a_fraction_of_a_second() {
    // Rounding down would send the client back before the time it was asked to wait.
    assertThat(policyWithRetryAfter(Duration.ofMillis(1500)).retryAfterSeconds()).isEqualTo(2);
    assertThat(policyWithRetryAfter(Duration.ofMillis(1001)).retryAfterSeconds()).isEqualTo(2);
  }

  private static StreamPolicy policyWithRetryAfter(Duration retryAfter) {
    return new StreamPolicy(
        500, 100, Duration.ofSeconds(20), StreamPolicy.DEFAULT_SUBSCRIBE_WITHIN, retryAfter);
  }

  // ---- helpers ----

  private TestSubscriber<StreamEvent> open(UUID user, OptionalLong lastEventId) {
    return open(env.streams(), user, lastEventId);
  }

  private TestSubscriber<StreamEvent> open(
      StreamNotificationsService service, UUID user, long lastEventId) {
    return open(service, user, OptionalLong.of(lastEventId));
  }

  private TestSubscriber<StreamEvent> open(
      StreamNotificationsService service, UUID user, OptionalLong lastEventId) {
    OpenStream stream = service.open(new Command(user, lastEventId, FAR)).block();
    TestSubscriber<StreamEvent> subscriber = TestSubscriber.create();
    stream.events().subscribe(subscriber);
    return subscriber;
  }

  private Flux<StreamEvent> eventsOf(UUID user, OptionalLong lastEventId, Instant expiresAt) {
    return env.streams()
        .open(new Command(user, lastEventId, expiresAt))
        .flatMapMany(OpenStream::events);
  }

  private List<OpenStream> openMany(UUID user, int count) {
    List<OpenStream> open = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      open.add(env.streams().open(new Command(user, OptionalLong.empty(), FAR)).block());
    }
    return open;
  }

  private static List<Long> cursorsOf(TestSubscriber<StreamEvent> received) {
    return received.getReceivedOnNext().stream()
        .filter(NotificationEvent.class::isInstance)
        .map(e -> ((NotificationEvent) e).notification().cursor())
        .toList();
  }

  private static List<Long> range(long from, long to) {
    return LongStream.rangeClosed(from, to).boxed().toList();
  }
}
