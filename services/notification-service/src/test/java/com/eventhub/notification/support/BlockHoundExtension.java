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

  static {
    // install(integration) keeps the integrations found by the service loader (Reactor's marks its
    // schedulers as non-blocking); BlockHound.builder() alone would not load them.
    BlockHound.install(BlockHoundExtension::allowTheDriversNonce);
  }

  /**
   * On Linux the JDK's SecureRandom reads /dev/urandom. The PostgreSQL R2DBC driver draws a nonce
   * from it while it authenticates (SCRAM) on an event-loop thread, and BlockHound reports the read
   * as a blocking call: every connection then fails. It never waits on anything (the kernel pool is
   * always ready) and it is the driver's, not ours. Windows has no such class, and naming a class
   * that does not exist disables the whole agent.
   */
  private static void allowTheDriversNonce(BlockHound.Builder builder) {
    if (existsInTheJdk(NATIVE_PRNG)) {
      builder.allowBlockingCallsInside(NATIVE_PRNG, "implNextBytes");
    }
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
