package com.eventhub.notification.application.service;

import static com.eventhub.notification.application.service.AppEnv.ALICE;
import static com.eventhub.notification.application.service.AppEnv.NOW;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.StreamEvent;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase.Command;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.test.subscriber.TestSubscriber;

/**
 * Leak test: 200 streams are opened and closed by every cause there is, and afterwards no slot is
 * held and nothing is subscribed to the broadcaster.
 */
class StreamLeakTest {

  private static final Instant FAR = NOW.plus(Duration.ofHours(1));
  private static final int ROUNDS = 40;

  private final AppEnv env = new AppEnv();

  @Test
  void should_hold_no_slot_and_no_subscription_when_200_streams_close_by_every_cause() {
    for (int round = 0; round < ROUNDS; round++) {
      clientLeavesWithoutClosing();
      tokenExpires();
      bufferOverflows();
      replayFails();
      neverSubscribed();
    }

    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.broadcaster.subscribers()).isZero();
  }

  @Test
  void should_hold_no_slot_when_slots_are_taken_and_released_concurrently_200_times() {
    Flux.range(0, 200)
        .flatMap(i ->
            env.streams()
                .open(new Command(ALICE, OptionalLong.empty(), FAR))
                .doOnNext(OpenStream::close)
                .onErrorResume(e -> Mono.empty())
                .subscribeOn(reactor.core.scheduler.Schedulers.parallel()))
        .blockLast();

    assertThat(env.slots.totalActive()).isZero();
  }

  /** The client disconnects: the web layer cancels, as when a heartbeat write fails. */
  private void clientLeavesWithoutClosing() {
    TestSubscriber<StreamEvent> subscriber = subscribe(open(env.streams(), FAR));
    env.arrive(ALICE);
    subscriber.cancel();
  }

  private void tokenExpires() {
    StepVerifier.withVirtualTime(() ->
            env.streams()
                .open(new Command(ALICE, OptionalLong.empty(), env.clock.instant().plusSeconds(5)))
                .flatMapMany(OpenStream::events))
        .expectSubscription()
        .thenAwait(Duration.ofSeconds(5))
        .expectComplete()
        .verify();
  }

  private void bufferOverflows() {
    StreamNotificationsService tiny = env.streams(new StreamPolicy(500, 1, Duration.ofSeconds(20)));
    TestSubscriber<StreamEvent> slow = TestSubscriber.builder().initialRequest(0).build();
    open(tiny, FAR).events().subscribe(slow);
    for (int i = 0; i < 4; i++) {
      env.arrive(ALICE);
    }
    assertThat(slow.isTerminated()).isTrue();
  }

  private void replayFails() {
    AppEnv failing = new AppEnv();
    failing.repository.failFindAfterWith(new IllegalStateException("down"));
    OpenStream stream = failing.streams().open(new Command(ALICE, OptionalLong.of(0), FAR)).block();
    TestSubscriber<StreamEvent> subscriber = TestSubscriber.create();
    stream.events().subscribe(subscriber);
    assertThat(subscriber.isTerminated()).isTrue();
    assertThat(failing.slots.totalActive()).isZero();
    assertThat(failing.broadcaster.subscribers()).isZero();
  }

  private void neverSubscribed() {
    open(env.streams(), FAR).close();
  }

  private OpenStream open(StreamNotificationsService service, Instant expiresAt) {
    return service.open(new Command(ALICE, OptionalLong.empty(), expiresAt)).block();
  }

  private static TestSubscriber<StreamEvent> subscribe(OpenStream stream) {
    TestSubscriber<StreamEvent> subscriber = TestSubscriber.create();
    stream.events().subscribe(subscriber);
    return subscriber;
  }
}
