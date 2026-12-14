package com.eventhub.notification.support;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import reactor.blockhound.BlockHound;

/**
 * Installs BlockHound once per JVM (CLAUDE.md, notification annex): a blocking call on a
 * non-blocking thread (an event loop, a Reactor scheduler) fails the test that caused it. Blocking
 * on the test's own thread, as {@code block()} in a test does, is not a violation.
 *
 * <p>It is registered with the service loader, so it is installed before the first test of the JVM
 * runs, not by the first class that asks for it. Installing it later redefines {@code Unsafe.park}
 * while Reactor's parallel workers are already parked in their queue: on a CI runner two of them
 * died with an {@code IllegalMonitorStateException} still holding the queue lock, and everything
 * scheduled on them waited for ever.
 */
public final class BlockHoundExtension implements BeforeAllCallback {

  private static final String NATIVE_PRNG = "sun.security.provider.NativePRNG$RandomIO";
  private static final String TIMER_QUEUE =
      "java.util.concurrent.ScheduledThreadPoolExecutor$DelayedWorkQueue";

  static {
    // install(integration) keeps the integrations found by the service loader (Reactor's marks its
    // schedulers as non-blocking); BlockHound.builder() alone would not load them.
    BlockHound.install(BlockHoundExtension::allowKnownShortWaits);
  }

  /**
   * On Linux the JDK's SecureRandom reads /dev/urandom. The PostgreSQL R2DBC driver draws a nonce
   * from it while it authenticates (SCRAM) on an event-loop thread, and BlockHound reports the read
   * as a blocking call: every connection then fails. It never waits on anything (the kernel pool is
   * always ready) and it is the driver's, not ours. Windows has no such class, and naming a class
   * that does not exist disables the whole agent.
   */
  private static void allowKnownShortWaits(BlockHound.Builder builder) {
    if (existsInTheJdk(NATIVE_PRNG)) {
      builder.allowBlockingCallsInside(NATIVE_PRNG, "implNextBytes");
    }
    allowTheTimerQueueLock(builder);
  }

  /**
   * Scheduling and cancelling a timer (the heartbeat's {@code Flux.interval}, a {@code Mono.delay})
   * from an event-loop thread takes the lock of the scheduler's delay queue. The lock is held for
   * microseconds, but when the timer thread has it at that very moment the event loop parks, and
   * BlockHound raised {@code BlockingOperationError} in the middle of cancelling a stream: its
   * cleanup stopped half way and the requests that followed on that server got no answer (seen only
   * in CI, by chance of timing). It is not a wait on anything outside the JVM. Only {@code offer}
   * and {@code remove} are allowed: any other blocking call still fails.
   */
  private static void allowTheTimerQueueLock(BlockHound.Builder builder) {
    builder.allowBlockingCallsInside(TIMER_QUEUE, "offer");
    builder.allowBlockingCallsInside(TIMER_QUEUE, "remove");
  }

  private static boolean existsInTheJdk(String className) {
    try {
      Class.forName(className, false, null);
      return true;
    } catch (ClassNotFoundException absent) {
      return false;
    }
  }

  @Override
  public void beforeAll(ExtensionContext context) {
    // Installed by the static initializer; this callback only makes sure the class is loaded.
  }
}
