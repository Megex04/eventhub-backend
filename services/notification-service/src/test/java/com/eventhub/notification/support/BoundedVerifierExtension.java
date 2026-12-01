package com.eventhub.notification.support;

import java.time.Duration;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import reactor.test.StepVerifier;

/**
 * Gives every {@code StepVerifier.verify()} of the suite a time limit. Without one it waits for
 * ever for a signal that a bug may never send (a stream that should end and does not), which is how
 * a mutation run once kept the machine busy for an hour. The limit is real time: tests in virtual
 * time advance it by hand and finish in milliseconds.
 *
 * <p>Registered by the service loader (see {@code META-INF/services}), so no test has to remember
 * it.
 */
public final class BoundedVerifierExtension implements BeforeAllCallback {

  private static final Duration LIMIT = Duration.ofSeconds(10);

  @Override
  public void beforeAll(ExtensionContext context) {
    StepVerifier.setDefaultTimeout(LIMIT);
  }
}
