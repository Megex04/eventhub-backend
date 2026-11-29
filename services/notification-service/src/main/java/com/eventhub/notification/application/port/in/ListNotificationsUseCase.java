package com.eventhub.notification.application.port.in;

import com.eventhub.notification.application.port.out.NotificationPage;
import java.util.UUID;
import reactor.core.publisher.Mono;

public interface ListNotificationsUseCase {

  int MAX_SIZE = 100;

  /**
   * Newest first. An {@code InvalidValueException} signal when {@code page} or {@code size} is out
   * of range.
   */
  Mono<NotificationPage> list(Query query);

  record Query(UUID userId, boolean unreadOnly, int page, int size) {}
}
