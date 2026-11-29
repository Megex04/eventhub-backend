package com.eventhub.notification.application.port.out;

import com.eventhub.notification.domain.Notification;
import java.util.UUID;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Live fan-out of stored notifications to the streams that are open right now. It is a hot source:
 * a subscriber only sees what is published after it subscribes, which is why a resuming stream
 * subscribes <b>before</b> it reads what it missed from the database.
 */
public interface NotificationBroadcaster {

  /**
   * Publishes a notification that is already committed. Best effort: it never fails the caller,
   * because the database, not this fan-out, is the source of truth (a stream that misses one
   * recovers it with {@code Last-Event-ID}).
   */
  Mono<Void> publish(Notification notification);

  /** What gets published from now on for this user, and nothing else. */
  Flux<Notification> subscribe(UUID userId);
}
