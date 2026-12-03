package com.eventhub.notification.infrastructure.adapter.in.messaging;

import org.springframework.cloud.stream.binding.BindingsLifecycleController;
import org.springframework.context.SmartLifecycle;

/**
 * Stops the consumer first when the service shuts down, so that the message in flight finishes (and
 * is published to the open streams) while they are still open, and no new one is taken. The order
 * is: consumer, streams ({@code StreamsShutdown}), web server, connection pool.
 *
 * <p>The binding stops on its own, but at the phase of the input bindings, which is below the web
 * server's: left alone it would stop after the streams were closed. A higher phase stops earlier.
 */
public final class ConsumerShutdown implements SmartLifecycle {

  /** Above the streams ({@code DEFAULT_PHASE - 512}), which are above the web server. */
  public static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 256;

  private final BindingsLifecycleController bindings;
  private final String binding;
  private volatile boolean running;

  public ConsumerShutdown(BindingsLifecycleController bindings, String binding) {
    this.bindings = bindings;
    this.binding = binding;
  }

  /** Nothing to start: the binding is started by its own lifecycle. */
  @Override
  public void start() {
    running = true;
  }

  @Override
  public void stop() {
    // Stopping a binding that is already stopped is harmless (a test, or a second stop).
    bindings.stop(binding);
    running = false;
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public int getPhase() {
    return PHASE;
  }
}
