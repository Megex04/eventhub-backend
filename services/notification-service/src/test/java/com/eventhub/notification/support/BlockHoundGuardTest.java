package com.eventhub.notification.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import reactor.blockhound.BlockingOperationError;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * The canary of the reactive rules: if BlockHound is not really installed, a test that blocks an
 * event-loop thread would pass, and this one says so.
 */
@ExtendWith(BlockHoundExtension.class)
class BlockHoundGuardTest {

  @Test
  void should_fail_when_a_blocking_call_runs_on_a_non_blocking_thread() {
    Object lock = new Object();

    Mono<String> blocking =
        Mono.delay(Duration.ofMillis(1))
            .map(tick -> {
              synchronized (lock) {
                try {
                  lock.wait(1);
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
              }
              return "blocked";
            });

    StepVerifier.create(blocking)
        .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(BlockingOperationError.class))
        .verify(Duration.ofSeconds(5));
  }

  @Test
  void should_not_complain_when_the_test_itself_blocks_on_its_own_thread() {
    String value =
        Mono.just("fine").delayElement(Duration.ofMillis(1)).block(Duration.ofSeconds(5));

    assertThat(value).isEqualTo("fine");
  }
}
