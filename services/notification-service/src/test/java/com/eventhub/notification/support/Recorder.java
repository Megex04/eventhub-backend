package com.eventhub.notification.support;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Result;
import com.eventhub.notification.application.port.out.IdGenerator;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.application.service.RecordNotificationService;
import com.eventhub.notification.domain.Notification;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/**
 * The real {@code RecordNotification} use case, built by hand without the consumer: it stores the
 * notification and only then publishes it, in the order production uses, so a test that records and
 * then reads the stream sees what a booking event would have caused.
 */
public final class Recorder {

  private final RecordNotificationUseCase record;

  public Recorder(
      NotificationRepository repository,
      NotificationBroadcaster broadcaster,
      IdGenerator ids,
      Clock clock) {
    this.record =
        new RecordNotificationService(
            repository,
            broadcaster,
            ids,
            clock,
            (notification, error) -> {
              throw new AssertionError(
                  "the live delivery of " + notification.cursor() + " failed", error);
            });
  }

  /** Records a {@code BookingExpired} for the user, as a booking event with a fresh message id. */
  public Notification expired(UUID user) {
    return expired(user, "msg-" + UUID.randomUUID());
  }

  public Notification expired(UUID user, String messageId) {
    Map<String, Object> data =
        Map.of(
            "userId", user.toString(),
            "bookingId", UUID.randomUUID().toString(),
            "eventId", UUID.randomUUID().toString(),
            "expiredAt", "2026-12-01T10:00:00Z");
    Result result = record.record(new Command(messageId, "BookingExpired", data)).block();
    if (result instanceof Result.Recorded recorded) {
      return recorded.notification();
    }
    throw new AssertionError("expected a recorded notification but got " + result);
  }
}
