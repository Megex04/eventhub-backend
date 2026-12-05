package com.eventhub.notification.support;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A deadline for something no JUnit timeout covers: the creation of the Spring context of a test
 * class. If it is still running after {@code limit}, the watchdog takes the evidence (while the
 * hang is still there), interrupts the thread, and, if the thread does not react within {@code
 * grace}, ends the forked JVM so that the build fails instead of waiting for the ten minutes of the
 * fork timeout.
 */
final class StartupWatchdog implements AutoCloseable {

  private static final ScheduledExecutorService TIMER =
      Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "startup-watchdog");
        thread.setDaemon(true);
        return thread;
      });

  private final AtomicBoolean finished = new AtomicBoolean();
  private final AtomicBoolean fired = new AtomicBoolean();
  private final ScheduledFuture<?> deadline;

  StartupWatchdog(
      Duration limit, Duration grace, Thread target, Runnable evidence, Runnable endTheJvm) {
    this.deadline =
        TIMER.schedule(
            () -> {
              if (finished.get()) {
                return;
              }
              fired.set(true);
              evidence.run();
              // Taking the evidence can be slow (it asks Docker): if the work finished meanwhile,
              // an interruption now would land on a healthy test.
              if (finished.get()) {
                return;
              }
              target.interrupt();
              TIMER.schedule(
                  () -> {
                    if (!finished.get()) {
                      endTheJvm.run();
                    }
                  },
                  grace.toMillis(),
                  TimeUnit.MILLISECONDS);
            },
            limit.toMillis(),
            TimeUnit.MILLISECONDS);
  }

  /** True when the limit passed before the work finished. */
  boolean fired() {
    return fired.get();
  }

  /** The work finished (well or badly): nothing is left to watch. */
  @Override
  public void close() {
    finished.set(true);
    deadline.cancel(false);
  }
}
