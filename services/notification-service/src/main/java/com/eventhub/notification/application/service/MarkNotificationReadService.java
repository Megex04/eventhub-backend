package com.eventhub.notification.application.service;

import com.eventhub.notification.application.port.in.MarkNotificationReadUseCase;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationNotFoundException;
import java.time.Clock;
import java.util.UUID;
import reactor.core.publisher.Mono;

public class MarkNotificationReadService implements MarkNotificationReadUseCase {

  private final NotificationRepository repository;
  private final Clock clock;

  public MarkNotificationReadService(NotificationRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  @Override
  public Mono<Notification> markRead(UUID userId, UUID notificationId) {
    return repository
        .findById(notificationId)
        .switchIfEmpty(Mono.error(() -> new NotificationNotFoundException(notificationId)))
        .flatMap(notification -> markRead(userId, notification));
  }

  /**
   * The domain decides (ownership, and whether anything changes); the store applies it only if
   * nobody read it first, and answers with the {@code readAt} that won.
   */
  private Mono<Notification> markRead(UUID userId, Notification notification) {
    boolean changed = notification.markReadBy(userId, clock);
    if (!changed) {
      return Mono.just(notification);
    }
    return repository
        .markRead(userId, notification.id(), notification.readAt().orElseThrow())
        .switchIfEmpty(Mono.error(() -> new NotificationNotFoundException(notification.id())));
  }
}
