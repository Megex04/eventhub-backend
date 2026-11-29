package com.eventhub.notification.application.service;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import com.eventhub.notification.application.port.out.IdGenerator;
import com.eventhub.notification.application.port.out.LiveDeliveryFailures;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.BookingEventMapping;
import com.eventhub.notification.domain.BookingEventMapping.Outcome;
import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import java.time.Clock;
import reactor.core.publisher.Mono;

public class RecordNotificationService implements RecordNotificationUseCase {

  private final NotificationRepository repository;
  private final NotificationBroadcaster broadcaster;
  private final IdGenerator ids;
  private final Clock clock;
  private final LiveDeliveryFailures failures;

  public RecordNotificationService(
      NotificationRepository repository,
      NotificationBroadcaster broadcaster,
      IdGenerator ids,
      Clock clock,
      LiveDeliveryFailures failures) {
    this.repository = repository;
    this.broadcaster = broadcaster;
    this.ids = ids;
    this.clock = clock;
    this.failures = failures;
  }

  @Override
  public Mono<Result> record(Command command) {
    // Deferred so that a malformed event is an error signal, never an exception on assembly.
    return Mono.defer(() -> map(command)).flatMap(this::store);
  }

  private Mono<Outcome> map(Command command) {
    return Mono.fromSupplier(() ->
        BookingEventMapping.map(
            ids.newId(), command.messageId(), command.type(), command.data(), clock.instant()));
  }

  private Mono<Result> store(Outcome outcome) {
    return switch (outcome) {
      case Outcome.Ignored ignored ->
          Mono.just(new Result.Ignored(ignored.type(), ignored.reason()));
      case Outcome.Mapped mapped -> insertAndPublish(mapped.draft());
    };
  }

  /**
   * The insert completes when the row is committed, and only then is it published: a stream that
   * reads the database after receiving it always finds it. A duplicate inserts nothing and so
   * publishes nothing.
   */
  private Mono<Result> insertAndPublish(NewNotification draft) {
    return repository
        .insertIfAbsent(draft)
        .flatMap(stored -> publishQuietly(stored).thenReturn((Result) new Result.Recorded(stored)))
        .switchIfEmpty(Mono.just(new Result.Duplicate()));
  }

  /**
   * The live delivery is best effort: whatever goes wrong there (a signal or an exception) is
   * recorded and swallowed, so the event is still acknowledged. It is stored, and a stream that
   * missed it recovers it from the database.
   */
  private Mono<Void> publishQuietly(Notification stored) {
    return Mono.defer(() -> broadcaster.publish(stored))
        .onErrorResume(error -> {
          failures.publishFailed(stored, error);
          return Mono.empty();
        });
  }
}
