package com.eventhub.notification.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** The deadline of a test class start: it fires when it must, and only then. */
class StartupWatchdogTest {

  private static final Duration SMALL = Duration.ofMillis(50);

  /** A thread blocked the way a hung connection is: waiting, and willing to be interrupted. */
  private static Thread blockedThread(AtomicBoolean interrupted) {
    CountDownLatch never = new CountDownLatch(1);
    Thread thread =
        new Thread(() -> {
          try {
            never.await();
          } catch (InterruptedException e) {
            interrupted.set(true);
          }
        });
    thread.setDaemon(true);
    thread.start();
    return thread;
  }

  @Test
  void should_take_the_evidence_and_interrupt_the_thread_when_the_limit_passes() {
    AtomicBoolean interrupted = new AtomicBoolean();
    AtomicBoolean evidence = new AtomicBoolean();
    Thread thread = blockedThread(interrupted);

    try (StartupWatchdog watchdog =
        new StartupWatchdog(
            SMALL, Duration.ofSeconds(30), thread, () -> evidence.set(true), () -> {})) {
      await().atMost(Duration.ofSeconds(10)).untilTrue(interrupted);

      assertThat(evidence).isTrue();
      assertThat(watchdog.fired()).isTrue();
    }
  }

  @Test
  void should_do_nothing_when_the_work_finishes_before_the_limit() {
    AtomicBoolean interrupted = new AtomicBoolean();
    AtomicBoolean evidence = new AtomicBoolean();
    Thread thread = blockedThread(interrupted);

    StartupWatchdog watchdog =
        new StartupWatchdog(
            Duration.ofMillis(300),
            Duration.ofSeconds(30),
            thread,
            () -> evidence.set(true),
            () -> {});
    watchdog.close();

    await()
        .during(Duration.ofMillis(600))
        .atMost(Duration.ofSeconds(10))
        .until(() -> !evidence.get() && !interrupted.get());
    assertThat(watchdog.fired()).isFalse();
    thread.interrupt();
  }

  @Test
  void should_end_the_jvm_when_the_thread_ignores_the_interruption() {
    AtomicBoolean ended = new AtomicBoolean();
    AtomicBoolean stop = new AtomicBoolean();
    Thread stubborn =
        new Thread(() -> {
          while (!stop.get()) {
            Thread.onSpinWait();
          }
        });
    stubborn.setDaemon(true);
    stubborn.start();

    try (StartupWatchdog ignored =
        new StartupWatchdog(SMALL, SMALL, stubborn, () -> {}, () -> ended.set(true))) {
      await().atMost(Duration.ofSeconds(10)).untilTrue(ended);
    } finally {
      stop.set(true);
    }
  }

  @Test
  void should_not_end_the_jvm_when_the_work_finishes_after_the_interruption() {
    AtomicBoolean interrupted = new AtomicBoolean();
    AtomicBoolean ended = new AtomicBoolean();
    Thread thread = blockedThread(interrupted);
    StartupWatchdog watchdog =
        new StartupWatchdog(SMALL, Duration.ofMillis(500), thread, () -> {}, () -> ended.set(true));

    await().atMost(Duration.ofSeconds(10)).untilTrue(interrupted);
    watchdog.close();

    await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(10)).until(() -> !ended.get());
  }

  @Test
  void should_not_interrupt_a_healthy_thread_when_the_work_finishes_while_the_evidence_is_taken()
      throws Exception {
    AtomicBoolean interrupted = new AtomicBoolean();
    Thread thread = blockedThread(interrupted);
    CountDownLatch evidenceStarted = new CountDownLatch(1);
    CountDownLatch evidenceMayEnd = new CountDownLatch(1);

    StartupWatchdog watchdog =
        new StartupWatchdog(
            SMALL,
            Duration.ofSeconds(30),
            thread,
            () -> {
              evidenceStarted.countDown();
              try {
                evidenceMayEnd.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            },
            () -> {});
    assertThat(evidenceStarted.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

    watchdog.close();
    evidenceMayEnd.countDown();

    await()
        .during(Duration.ofMillis(600))
        .atMost(Duration.ofSeconds(10))
        .until(() -> !interrupted.get());
    thread.interrupt();
  }
}
