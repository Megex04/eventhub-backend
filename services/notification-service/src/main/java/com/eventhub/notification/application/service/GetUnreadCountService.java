package com.eventhub.notification.application.service;

import com.eventhub.notification.application.port.in.GetUnreadCountUseCase;
import com.eventhub.notification.application.port.out.NotificationRepository;
import java.util.UUID;
import reactor.core.publisher.Mono;

public class GetUnreadCountService implements GetUnreadCountUseCase {

  private final NotificationRepository repository;

  public GetUnreadCountService(NotificationRepository repository) {
    this.repository = repository;
  }

  @Override
  public Mono<Long> unreadCount(UUID userId) {
    return repository.countUnread(userId);
  }
}
