package com.eventhub.notification.support;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import reactor.blockhound.BlockHound;

/**
 * Installs BlockHound once per JVM (CLAUDE.md, notification annex): a blocking call on a
 * non-blocking thread (an event loop, a Reactor scheduler) fails the test that caused it. Blocking
 * on the test's own thread, as {@code block()} in a test does, is not a violation.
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
