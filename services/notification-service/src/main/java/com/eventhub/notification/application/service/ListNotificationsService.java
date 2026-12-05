package com.eventhub.notification.application.service;

import com.eventhub.notification.application.port.in.ListNotificationsUseCase;
import com.eventhub.notification.application.port.out.NotificationPage;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.InvalidValueException;
import reactor.core.publisher.Mono;

public class ListNotificationsService implements ListNotificationsUseCase {

  private final NotificationRepository repository;

  public ListNotificationsService(NotificationRepository repository) {
    this.repository = repository;
  }

  @Override
  public Mono<NotificationPage> list(Query query) {
    return Mono.defer(() -> {
      validate(query);
      return repository.findPage(query.userId(), query.unreadOnly(), query.page(), query.size());
    });
  }

  private static void validate(Query query) {
    if (query.page() < 0) {
      throw new InvalidValueException("page", "page must not be negative");
    }
    if (query.size() < 1 || query.size() > MAX_SIZE) {
      throw new InvalidValueException("size", "size must be between 1 and " + MAX_SIZE);
    }
  }
}
