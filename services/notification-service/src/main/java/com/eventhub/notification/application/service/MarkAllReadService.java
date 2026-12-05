package com.eventhub.notification.application.service;

import com.eventhub.notification.application.port.in.MarkAllReadUseCase;
import com.eventhub.notification.application.port.out.NotificationRepository;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import reactor.core.publisher.Mono;

public class MarkAllReadService implements MarkAllReadUseCase {

  private final NotificationRepository repository;
  private final Clock clock;

  public MarkAllReadService(NotificationRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  /**
   * One statement for the whole user: no read-then-write, so concurrent calls count each row once.
   */
  @Override
  public Mono<Long> markAllRead(UUID userId) {
    return Mono.defer(() ->
        // PostgreSQL keeps microseconds: what is read back must equal what was set.
        repository.markAllRead(userId, clock.instant().truncatedTo(ChronoUnit.MICROS)));
  }
}
