package com.eventhub.notification.support;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A deadline for the start of every test class, from {@code beforeAll} to the first {@code
 * beforeEach}: that stretch is where the Spring context is created, and neither {@code @Timeout}
 * nor the lifecycle timeout of JUnit covers it. A context that does not start within {@link #LIMIT}
 * leaves its evidence in {@code target/stall-evidence} (see {@link StallEvidence}) and fails the
 * class in a couple of minutes, not in the ten of the fork timeout. Registered by the service
 * loader.
 *
 * <p>The limit can be changed for a run with {@code -Deventhub.test.startup-limit-seconds=...}.
 */
public final class StartupWatchdogExtension
    implements BeforeAllCallback, BeforeEachCallback, AfterAllCallback {

  private static final Logger log = LoggerFactory.getLogger(StartupWatchdogExtension.class);

  /** A normal context takes seconds; two minutes is far from any real slowness. */
  static final Duration LIMIT =
      Duration.ofSeconds(Long.getLong("eventhub.test.startup-limit-seconds", 120));

  private static final Duration GRACE = Duration.ofSeconds(20);

  private static volatile StartupWatchdog current;

  @Override
  public void beforeAll(ExtensionContext context) {
    closeCurrent();
    String testClass = context.getRequiredTestClass().getName();
    Thread main = Thread.currentThread();
    current =
        new StartupWatchdog(
            LIMIT,
            GRACE,
            main,
            () -> {
              Path folder =
                  StallEvidence.collect(
                      "The start of "
                          + testClass
                          + " did not finish within "
                          + LIMIT.toSeconds()
                          + " s");
              log.error(
                  "STARTUP HUNG: {} did not start within {} s; evidence in {}",
                  testClass,
                  LIMIT.toSeconds(),
                  folder);
            },
            () -> {
              log.error("STARTUP HUNG and the thread ignored the interruption: ending the JVM");
              Runtime.getRuntime().halt(70);
            });
  }

  @Override
  public void beforeEach(ExtensionContext context) {
    closeCurrent();
  }

  @Override
  public void afterAll(ExtensionContext context) {
    closeCurrent();
  }

  private static void closeCurrent() {
    StartupWatchdog watchdog = current;
    current = null;
    if (watchdog != null) {
      watchdog.close();
    }
  }
}
