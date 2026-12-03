package com.eventhub.notification.infrastructure.adapter.out.live;

import org.springframework.context.SmartLifecycle;

/**
 * Closes the open streams when the service stops. With graceful shutdown the web server waits for
 * the requests in progress, and an event stream never ends by itself: without this it would hold
 * the shutdown until the timeout. The clients reconnect to another instance and resume with {@code
 * Last-Event-ID}.
 *
 * <p>It stops before the web server starts its graceful shutdown (a higher phase stops earlier) and
 * before the message consumer, so a message still in flight finishes, is stored and is simply not
 * delivered live.
 */
public final class StreamsShutdown implements SmartLifecycle {

  /** The graceful shutdown of the web server is at {@code DEFAULT_PHASE - 1024}. */
  public static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 512;

  private final SinkNotificationBroadcaster broadcaster;
  private volatile boolean running;

  public StreamsShutdown(SinkNotificationBroadcaster broadcaster) {
    this.broadcaster = broadcaster;
  }

  @Override
  public void start() {
    broadcaster.reopen();
    running = true;
  }

  @Override
  public void stop() {
    broadcaster.close();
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
