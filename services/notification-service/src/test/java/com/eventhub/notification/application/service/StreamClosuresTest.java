package com.eventhub.notification.application.service;

import static com.eventhub.notification.application.service.AppEnv.ALICE;
import static com.eventhub.notification.application.service.AppEnv.NOW;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.StreamEvent;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase.Command;
import com.eventhub.notification.application.port.in.StreamOverflowException;
import com.eventhub.notification.application.port.out.StreamClosures.Closure;
import com.eventhub.notification.application.stream.StreamCloseReason;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;
import reactor.test.subscriber.TestSubscriber;

/**
 * Every stream says why it closed, once, and with only what an operator needs: the reason, the last
 * cursor it sent and the class of the failure. Never the message of a failure, which can carry a
 * fragment of a payload.
 */
class StreamClosuresTest {

  private static final Instant FAR = NOW.plus(Duration.ofDays(1));

  private final AppEnv env = new AppEnv();

  @Test
  void should_report_a_client_disconnect_when_the_client_cancels() {
    TestSubscriber<StreamEvent> client = TestSubscriber.create();
    env.streams()
        .open(new Command(ALICE, OptionalLong.empty(), FAR))
        .block()
        .events()
        .subscribe(client);

    client.cancel();

    assertThat(env.closures.reasons()).containsExactly(StreamCloseReason.CLIENT_DISCONNECT);
  }

  @Test
  void should_report_a_client_disconnect_when_the_stream_is_closed_without_being_subscribed() {
    OpenStream stream = env.streams().open(new Command(ALICE, OptionalLong.empty(), FAR)).block();

    stream.close();

    assertThat(env.closures.reasons()).containsExactly(StreamCloseReason.CLIENT_DISCONNECT);
  }

  @Test
  void should_report_a_shutdown_and_not_a_disconnect_or_an_error_when_the_live_source_closes() {
    TestSubscriber<StreamEvent> client = TestSubscriber.create();
    env.streams()
        .open(new Command(ALICE, OptionalLong.empty(), FAR))
        .block()
        .events()
        .subscribe(client);

    env.broadcaster.close();

    assertThat(env.closures.all())
        .singleElement()
        .satisfies(closure -> {
          assertThat(closure.reason()).isEqualTo(StreamCloseReason.SHUTDOWN);
          assertThat(closure.failure()).isEmpty();
        });
  }

  @Test
  void should_report_the_token_expiry_when_the_stream_ends_because_the_token_expires() {
    Instant expiresAt = NOW.plusSeconds(30);

    StepVerifier.withVirtualTime(() ->
            env.streams()
                .open(new Command(ALICE, OptionalLong.empty(), expiresAt))
                .flatMapMany(OpenStream::events))
        .expectSubscription()
        .thenAwait(Duration.ofSeconds(30))
        .thenConsumeWhile(event -> true)
        .expectComplete()
        .verify(Duration.ofSeconds(10));

    assertThat(env.closures.reasons()).containsExactly(StreamCloseReason.TOKEN_EXPIRED);
  }

  @Test
  void should_report_an_overflow_with_its_class_when_the_live_buffer_fills_up() {
    TestSubscriber<StreamEvent> slow = TestSubscriber.builder().initialRequest(0).build();
    env.streams(new StreamPolicy(500, 3, Duration.ofSeconds(20)))
        .open(new Command(ALICE, OptionalLong.empty(), FAR))
        .block()
        .events()
        .subscribe(slow);

    for (int i = 0; i < 6; i++) {
      env.arrive(ALICE);
    }

    assertThat(env.closures.all())
        .singleElement()
        .satisfies(closure -> {
          assertThat(closure.reason()).isEqualTo(StreamCloseReason.OVERFLOW);
          assertThat(closure.failure()).contains(StreamOverflowException.class);
        });
  }

  @Test
  void should_report_an_error_with_the_last_cursor_and_the_class_when_the_second_page_fails() {
    env.seed(ALICE, 5);
    env.repository.beforeFindAfter(call -> {
      if (call == 2) {
        env.repository.failFindAfterWith(new IllegalStateException("secret-payload-4321.09"));
      }
    });
    TestSubscriber<StreamEvent> client = TestSubscriber.create();

    env.streams(new StreamPolicy(2, 100, Duration.ofSeconds(20)))
        .open(new Command(ALICE, OptionalLong.of(0), FAR))
        .block()
        .events()
        .subscribe(client);

    assertThat(env.closures.all())
        .singleElement()
        .satisfies(closure -> {
          assertThat(closure.reason()).isEqualTo(StreamCloseReason.ERROR);
          assertThat(closure.lastCursor()).hasValue(2);
          assertThat(closure.failure()).contains(IllegalStateException.class);
        });
  }

  @Test
  void should_report_a_subscribe_timeout_when_nobody_subscribes_within_the_limit() {
    StepVerifier.withVirtualTime(
            () -> env.streams().open(new Command(ALICE, OptionalLong.empty(), FAR)))
        .expectNextCount(1)
        .thenAwait(Duration.ofSeconds(15))
        .verifyComplete();

    assertThat(env.closures.reasons()).containsExactly(StreamCloseReason.SUBSCRIBE_TIMEOUT);
  }

  @Test
  void should_report_a_stream_once_when_it_is_closed_and_then_cancelled() {
    TestSubscriber<StreamEvent> client = TestSubscriber.create();
    OpenStream stream = env.streams().open(new Command(ALICE, OptionalLong.empty(), FAR)).block();
    stream.events().subscribe(client);

    stream.close();
    client.cancel();

    assertThat(env.closures.all()).hasSize(1);
  }

  @Test
  void should_report_no_last_cursor_when_nothing_was_sent() {
    OpenStream stream = env.streams().open(new Command(ALICE, OptionalLong.empty(), FAR)).block();

    stream.close();

    assertThat(env.closures.all())
        .singleElement()
        .extracting(Closure::lastCursor)
        .isEqualTo(OptionalLong.empty());
  }
}
