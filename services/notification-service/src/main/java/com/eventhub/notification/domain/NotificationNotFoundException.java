package com.eventhub.notification.domain;

import java.util.UUID;

/**
 * The notification does not exist <b>or belongs to somebody else</b>: the two cases are one type
 * with one message on purpose, so a caller cannot probe which ids exist (maps to HTTP 404).
 */
public final class NotificationNotFoundException extends DomainException {

  private final UUID notificationId;

  public NotificationNotFoundException(UUID notificationId) {
    super("Notification %s not found".formatted(notificationId));
    this.notificationId = notificationId;
  }

  public UUID notificationId() {
    return notificationId;
  }
}
