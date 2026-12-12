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
 * runs, not by the first class that asks for it. Installing it later redefines {@code
 * Unsafe.park} while Reactor's parallel workers are already parked in their queue: on a CI runner
 * two of them died with an {@code IllegalMonitorStateException} still holding the queue lock, and
 * everything scheduled on them waited for ever.
 */
public final class BlockHoundExtension implements BeforeAllCallback {

  static {
    BlockHound.install();
  }

  @Override
  public void beforeAll(ExtensionContext context) {
    // Installed by the static initializer; this callback only makes sure the class is loaded.
  }
}
