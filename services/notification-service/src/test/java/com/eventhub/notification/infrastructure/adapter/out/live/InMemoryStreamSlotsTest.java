package com.eventhub.notification.infrastructure.adapter.out.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventhub.notification.application.port.in.TooManyStreamsException;
import com.eventhub.notification.application.port.out.StreamSlots.Slot;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

class InMemoryStreamSlotsTest {

  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
  private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-0000000000a2");

  private final InMemoryStreamSlots slots = new InMemoryStreamSlots(5);

  @Test
  void should_give_exactly_five_slots_and_refuse_fifteen_when_twenty_open_at_once() {
    List<Boolean> outcomes =
        Flux.range(0, 20)
            .flatMap(i ->
                slots
                    .acquire(USER)
                    .map(slot -> true)
                    .onErrorReturn(TooManyStreamsException.class, false)
                    .subscribeOn(Schedulers.parallel()))
            .collectList()
            .as(InMemoryStreamSlotsTest::blockWithDump);

    assertThat(outcomes).filteredOn(ok -> ok).hasSize(5);
    assertThat(outcomes).filteredOn(ok -> !ok).hasSize(15);
    assertThat(slots.active(USER)).isEqualTo(5);
  }

  @Test
  void should_report_the_limit_in_the_refusal_when_the_user_is_at_it() {
    for (int i = 0; i < 5; i++) {
      slots.acquire(USER).block();
    }

    StepVerifier.create(slots.acquire(USER))
        .expectErrorSatisfies(error ->
            assertThat(error)
                .isInstanceOf(TooManyStreamsException.class)
                .hasFieldOrPropertyWithValue("limit", 5))
        .verify();
  }

  @Test
  void should_count_the_slots_of_each_user_apart_when_two_users_open_streams() {
    for (int i = 0; i < 5; i++) {
      slots.acquire(USER).block();
    }

    StepVerifier.create(slots.acquire(OTHER)).expectNextCount(1).verifyComplete();
    assertThat(slots.active(USER)).isEqualTo(5);
    assertThat(slots.active(OTHER)).isEqualTo(1);
  }

  @Test
  void should_free_a_place_when_a_slot_is_released() {
    Slot first = slots.acquire(USER).block();
    for (int i = 0; i < 4; i++) {
      slots.acquire(USER).block();
    }

    first.release();

    StepVerifier.create(slots.acquire(USER)).expectNextCount(1).verifyComplete();
  }

  @Test
  void should_free_only_one_place_when_the_same_slot_is_released_twice() {
    Slot first = slots.acquire(USER).block();
    slots.acquire(USER).block();

    first.release();
    first.release();
    first.release();

    assertThat(slots.active(USER)).isEqualTo(1);
  }

  @Test
  void should_not_open_a_place_of_another_slot_when_a_slot_is_released_twice() {
    Slot first = slots.acquire(USER).block();
    for (int i = 0; i < 4; i++) {
      slots.acquire(USER).block();
    }
    first.release();
    first.release();

    assertThat(slots.active(USER)).isEqualTo(4);
    slots.acquire(USER).block();
    StepVerifier.create(slots.acquire(USER)).expectError(TooManyStreamsException.class).verify();
  }

  @Test
  void should_forget_the_user_when_the_last_slot_is_released() {
    Slot only = slots.acquire(USER).block();

    only.release();

    assertThat(slots.active(USER)).isZero();
    assertThat(slots.totalActive()).isZero();
  }

  @Test
  void should_take_the_slot_when_subscribed_and_not_when_assembled() {
    Mono<Slot> acquisition = slots.acquire(USER);

    assertThat(slots.active(USER)).isZero();
    acquisition.block();
    acquisition.block();

    assertThat(slots.active(USER)).isEqualTo(2);
  }

  @Test
  void should_end_with_no_slot_when_taken_and_released_concurrently() {
    Flux.range(0, 500)
        .flatMap(i ->
            slots
                .acquire(USER)
                .doOnNext(Slot::release)
                .onErrorResume(TooManyStreamsException.class, e -> Mono.empty())
                .subscribeOn(Schedulers.parallel()))
        .then()
        .as(InMemoryStreamSlotsTest::blockWithDump);

    assertThat(slots.totalActive()).isZero();
  }

  @Test
  void should_require_a_positive_limit_when_it_is_created() {
    assertThatThrownBy(() -> new InMemoryStreamSlots(0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // TEMPORARY diagnostic: these two tests hang on the CI runner but not on developer machines.
  // When the wait expires it prints the scheduler in use and every thread, then fails.
  private static <T> T blockWithDump(Mono<T> mono) {
    try {
      return mono.block(Duration.ofSeconds(15));
    } catch (IllegalStateException timeout) {
      System.err.println("DIAG parallel scheduler: " + Schedulers.parallel());
      System.err.println("DIAG processors=" + Runtime.getRuntime().availableProcessors());
      for (ThreadInfo thread : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
        System.err.print("DIAG " + thread);
      }
      throw timeout;
    }
  }
}
