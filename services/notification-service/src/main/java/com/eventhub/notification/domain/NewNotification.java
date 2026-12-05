package com.eventhub.notification.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * A notification that has not been stored yet: it has no cursor, because the database assigns it
 * when the row is inserted. Once stored it becomes a {@link Notification}; the two forms keep a
 * "cursor that may be null" out of the model.
 *
 * @param sourceMessageId the {@code messageId} of the event: together with the user it makes the
 *     insertion idempotent, so an at-least-once duplicate cannot create a second notification
 */
public record NewNotification(
    UUID id, UUID userId, String sourceMessageId, NotificationPayload payload, Instant createdAt) {

  public NewNotification {
    Validation.requiredId("id", id);
    Validation.requiredId("userId", userId);
    Validation.requiredText("sourceMessageId", sourceMessageId);
    Validation.required("payload", payload);
    // PostgreSQL keeps microseconds: what is read back must equal what was created.
    createdAt = Validation.required("createdAt", createdAt).truncatedTo(ChronoUnit.MICROS);
  }

  public static NewNotification of(
      UUID id,
      UUID userId,
      String sourceMessageId,
      NotificationPayload payload,
      Instant createdAt) {
    return new NewNotification(id, userId, sourceMessageId, payload, createdAt);
  }

  public NotificationType type() {
    return payload.type();
  }

  /** The stored form, once the database has assigned the cursor. */
  public Notification persistedWith(long cursor) {
    return Notification.restore(id, cursor, userId, payload, createdAt, null);
  }
}
