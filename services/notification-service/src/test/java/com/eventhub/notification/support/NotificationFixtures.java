package com.eventhub.notification.support;

import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.Money;
import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import java.time.Instant;
import java.util.UUID;

/** Stores notifications through the repository, for the tests that start from existing data. */
public final class NotificationFixtures {

  private NotificationFixtures() {}

  /** An unread BookingExpired notification of the user, created at {@code createdAt}. */
  public static Notification seed(
      NotificationRepository repository, UUID user, String sourceMessageId, Instant createdAt) {
    return seed(repository, user, sourceMessageId, expired(createdAt), createdAt);
  }

  public static Notification seed(
      NotificationRepository repository,
      UUID user,
      String sourceMessageId,
      NotificationPayload payload,
      Instant createdAt) {
    return repository
        .insertIfAbsent(
            NewNotification.of(UUID.randomUUID(), user, sourceMessageId, payload, createdAt))
        .block();
  }

  public static NotificationPayload expired(Instant at) {
    return new NotificationPayload.BookingExpired(UUID.randomUUID(), UUID.randomUUID(), at);
  }

  /** A payload with values nobody else would write, to look for them where they must not be. */
  public static NotificationPayload confirmedWithMarkers(UUID bookingId, Instant at) {
    return new NotificationPayload.BookingConfirmed(
        bookingId, UUID.randomUUID(), UUID.randomUUID(), Money.of("4321.09", "PEN"), at);
  }
}
