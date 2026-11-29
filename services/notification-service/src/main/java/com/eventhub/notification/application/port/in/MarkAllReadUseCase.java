package com.eventhub.notification.application.port.in;

import java.util.UUID;
import reactor.core.publisher.Mono;

public interface MarkAllReadUseCase {

  /** How many notifications changed in this call (0 when all were already read). */
  Mono<Long> markAllRead(UUID userId);
}
