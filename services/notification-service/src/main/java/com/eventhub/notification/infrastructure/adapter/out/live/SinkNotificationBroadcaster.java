package com.eventhub.notification.infrastructure.adapter.out.live;

import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.domain.Notification;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * In-memory fan-out of a single instance (ADR 0011): one hot sink, and each subscriber filters its
 * own user's notifications. Nothing is kept for late subscribers, and a user never sees another
 * user's notification because the filter is applied per subscription.
 */
public final class SinkNotificationBroadcaster implements NotificationBroadcaster {

  private volatile Sinks.Many<Notification> sink = newSink();
  private final AtomicInteger subscribers = new AtomicInteger();

  @Override
  public Mono<Void> publish(Notification notification) {
    return Mono.fromRunnable(() -> emit(notification));
  }

  @Override
  public Flux<Notification> subscribe(UUID userId) {
    return Flux.defer(() -> sink.asFlux())
        .filter(notification -> notification.userId().equals(userId))
        .doOnSubscribe(subscription -> subscribers.incrementAndGet())
        .doFinally(signal -> subscribers.decrementAndGet());
  }

  /**
   * Ends every live source: the streams that read from it finish, and what is published afterwards
   * (a message that was in flight while the service shut down) is stored and goes nowhere.
   */
  public synchronized void close() {
    sink.tryEmitComplete();
  }

  /**
   * Starts a new live source after {@link #close()}: a service that is stopped and started again (a
   * paused context, a restart) must deliver again. Streams that were open stay closed.
   */
  public synchronized void reopen() {
    sink = newSink();
  }

  private static Sinks.Many<Notification> newSink() {
    return Sinks.many().multicast().directBestEffort();
  }

  /** Streams subscribed right now: 0 once every stream is closed (a leak shows up here). */
  public int subscribers() {
    return subscribers.get();
  }

  /** Emissions must not overlap; the result (no subscriber, slow subscriber) is not an error. */
  private synchronized void emit(Notification notification) {
    sink.tryEmitNext(notification);
  }
}
