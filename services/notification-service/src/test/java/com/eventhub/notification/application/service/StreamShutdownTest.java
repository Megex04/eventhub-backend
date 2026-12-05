package com.eventhub.notification.application.service;

import static com.eventhub.notification.application.service.AppEnv.ALICE;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.StreamEvent;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase.Command;
import com.eventhub.notification.application.stream.StreamCloseReason;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.test.scheduler.VirtualTimeScheduler;
import reactor.test.subscriber.TestSubscriber;

/**
 * When the service stops, the live source is closed and every stream must end with it, whatever it
 * was doing: waiting, in the middle of a replay, or with the timer of its token pending. A stream
 * that stays open holds the graceful shutdown of the web server until its timeout (found by the
 * smoke test: 20 s of waiting).
 */
class StreamShutdownTest {

  private static final Instant FAR = AppEnv.NOW.plus(Duration.ofDays(1));

  private final AppEnv env = new AppEnv();

  @AfterEach
  void restoreTime() {
    VirtualTimeScheduler.reset();
  }

  private TestSubscriber<StreamEvent> open(OptionalLong lastEventId) {
    OpenStream stream = env.streams().open(new Command(ALICE, lastEventId, FAR)).block();
    TestSubscriber<StreamEvent> client = TestSubscriber.create();
    stream.events().subscribe(client);
    return client;
  }

  @Test
  void should_complete_the_stream_and_free_everything_when_the_live_source_closes_while_idle() {
    TestSubscriber<StreamEvent> client = open(OptionalLong.empty());
    assertThat(env.broadcaster.subscribers()).isEqualTo(1);

    env.broadcaster.close();

    client.block(Duration.ofSeconds(5));
    assertThat(client.isTerminatedComplete()).as("the stream completed").isTrue();
    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.broadcaster.subscribers()).isZero();
    assertThat(env.closures.reasons()).containsExactly(StreamCloseReason.SHUTDOWN);
  }

  @Test
  void should_complete_the_stream_without_error_when_the_live_source_closes_during_a_replay() {
    env.seed(ALICE, 1200);
    env.repository.beforeFindAfter(call -> {
      if (call == 2) {
        env.broadcaster.close();
      }
    });

    TestSubscriber<StreamEvent> client = open(OptionalLong.of(0));

    client.block(Duration.ofSeconds(5));
    assertThat(client.isTerminatedComplete()).as("the stream completed, not failed").isTrue();
    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.broadcaster.subscribers()).isZero();
    assertThat(env.closures.reasons()).containsExactly(StreamCloseReason.SHUTDOWN);
  }

  /**
   * The heartbeat is a periodic timer: while it lives, each tick schedules the next, so the count
   * of scheduled tasks grows as the time passes; once cancelled it stops growing. The control shows
   * the growth while the stream is open. (The token timer is a one-shot delay inside {@code
   * takeUntilOther}, which Reactor cancels when the flow ends.)
   */
  @Test
  void should_complete_the_stream_and_cancel_its_timers_when_the_token_timer_is_pending() {
    VirtualTimeScheduler time = VirtualTimeScheduler.getOrSet();
    TestSubscriber<StreamEvent> client = open(OptionalLong.empty());
    long scheduled = time.getScheduledTaskCount();
    time.advanceTimeBy(Duration.ofSeconds(65));
    assertThat(time.getScheduledTaskCount())
        .as("control: the heartbeat keeps scheduling while the stream lives")
        .isGreaterThan(scheduled);

    env.broadcaster.close();
    client.block(Duration.ofSeconds(5));
    long afterShutdown = time.getScheduledTaskCount();
    time.advanceTimeBy(Duration.ofDays(2));

    assertThat(client.isTerminatedComplete()).as("the stream completed").isTrue();
    assertThat(time.getScheduledTaskCount()).as("no timer keeps running").isEqualTo(afterShutdown);
    assertThat(env.slots.totalActive()).isZero();
    assertThat(env.closures.reasons()).containsExactly(StreamCloseReason.SHUTDOWN);
  }
}
