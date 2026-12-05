package com.eventhub.notification.application.port.in;

import com.eventhub.notification.domain.Notification;
import java.util.UUID;
import reactor.core.publisher.Mono;

public interface MarkNotificationReadUseCase {

  /**
   * Idempotent: a notification that was already read keeps its original {@code readAt}. A missing
   * id and somebody else's id both signal {@code NotificationNotFoundException}.
   */
  Mono<Notification> markRead(UUID userId, UUID notificationId);
}
