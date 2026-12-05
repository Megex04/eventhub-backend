package com.eventhub.notification.application.port.out;

import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import java.time.Instant;
import java.util.UUID;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Reactive storage of notifications. Every operation is one atomic statement: there is no
 * read-modify-write across calls, so concurrent callers cannot step on each other.
 */
public interface NotificationRepository {

  /**
   * Stores the draft unless the user already has a notification from the same source message.
   *
   * @return the stored notification with the cursor the database assigned, or empty when it was a
   *     duplicate (an at-least-once redelivery)
   */
  Mono<Notification> insertIfAbsent(NewNotification draft);

  Mono<Notification> findById(UUID id);

  /**
   * Marks the user's notification read at {@code readAt} only if it is still unread (the first call
   * wins; a read one keeps its {@code readAt}). Somebody else's notification is exactly as if it
   * did not exist: nothing changes and the result is empty.
   *
   * @return the notification as stored afterwards, with the {@code readAt} that won; empty when the
   *     id does not exist or belongs to another user
   */
  Mono<Notification> markRead(UUID userId, UUID id, Instant readAt);

  /**
   * Marks every unread notification of the user as read in one statement.
   *
   * @return how many changed (0 when everything was already read)
   */
  Mono<Long> markAllRead(UUID userId, Instant readAt);

  Mono<Long> countUnread(UUID userId);

  /** Newest first (by cursor); only the user's own. {@code page} starts at 0. */
  Mono<NotificationPage> findPage(UUID userId, boolean unreadOnly, int page, int size);

  /**
   * The user's notifications with {@code cursor > afterCursor}, oldest first, at most {@code
   * limit}: what a stream that reconnects with {@code Last-Event-ID} has missed.
   */
  Flux<Notification> findAfter(UUID userId, long afterCursor, int limit);
}
