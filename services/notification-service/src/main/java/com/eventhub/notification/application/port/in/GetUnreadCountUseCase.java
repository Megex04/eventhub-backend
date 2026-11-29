package com.eventhub.notification.application.port.in;

import java.util.UUID;
import reactor.core.publisher.Mono;

public interface GetUnreadCountUseCase {

  Mono<Long> unreadCount(UUID userId);
}
